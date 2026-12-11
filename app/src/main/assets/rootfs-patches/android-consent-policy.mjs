/** Android deployment policy. A guard prevents other waterfall listeners bypassing consent. */
export const name = 'android-consent-policy';
export const inject = ['tools'];
export const CONSENT = '[android-consent-required]';

const READ_ONLY_TOOLS = new Set([
  'read', 'read_file', 'read_image', 'list_directory', 'search', 'glob', 'grep',
  'web_fetch', 'web_search', 'job_output', 'terminal_read', 'terminal_list',
]);
const WRITE_TOOLS = new Set(['write', 'edit', 'create', 'write_file', 'edit_file']);
const EXEC_TOOLS = new Set(['bash', 'shell', 'exec', 'python', 'js', 'node', 'run_code', 'terminal_open', 'terminal_send']);
const DESTRUCTIVE_TOOL_RE = /(?:^|[._-])(?:delete|remove|unlink|rename|move|rmdir|truncate)(?:$|[._-])/i;
const DESTRUCTIVE_FS_ACTIONS = new Set(['delete', 'remove', 'unlink', 'rename', 'move', 'rmdir', 'truncate']);
const PATCH_DESTRUCTIVE_RE = /(?:^\*{3}\s*(?:delete file|move to):|^\+\+\+\s+\/dev\/null(?:\s|$)|(?:delete file:|move to:))/im;

const SENSITIVE_PATH_PATTERNS = [
  /(?:^|\/)\.git(?:\/|$)/i,
  /(?:^|\/)\.github\/workflows(?:\/|$)/i,
  /(?:^|\/)\.env(?:\..+)?$/i,
  /(?:^|\/)(?:build\.gradle(?:\.kts)?|settings\.gradle(?:\.kts)?|gradle\.properties|gradlew(?:\.bat)?)$/i,
  /(?:^|\/)(?:makefile|cmakelists\.txt|dockerfile|docker-compose\.ya?ml|package\.json|pnpm-lock\.yaml|package-lock\.json|cargo\.toml|pyproject\.toml|setup\.py)$/i,
  /\.(?:sh|bash|zsh|ps1|bat|cmd)$/i,
];

const SHELL_META_RE = /[\n\r;|&`<>]|(?:\$\()|\$\{/;
const SAFE_READ_ONLY_SHELL_RE = /^(?:pwd|ls|cat|head|tail|wc|stat|file|which|whoami|uname|date|echo|rg|grep|git\s+(?:status|log|diff|show|branch|rev-parse|ls-files))(?:\s|$)/;
const UNSAFE_READ_ONLY_FLAGS_RE = /(?:^|\s)(?:-i\b|--in-place\b|-exec\b|-execdir\b|-delete\b|-ok\b|--output\b|-o\b)/;

function safeStringify(value, maxLen = 4096) {
  try {
    const raw = typeof value === 'string' ? value : JSON.stringify(value ?? {});
    return raw.length > maxLen ? `${raw.slice(0, maxLen)}…` : raw;
  } catch {
    return '[unserializable]';
  }
}

function collectCandidatePaths(args) {
  if (!args || typeof args !== 'object') return [];
  const out = [];
  for (const key of ['path', 'file_path', 'filePath', 'target', 'targetPath', 'destination', 'dest', 'to', 'from', 'oldPath', 'newPath']) {
    if (typeof args[key] === 'string' && args[key].trim()) out.push(args[key].trim());
  }
  if (Array.isArray(args.paths)) {
    for (const p of args.paths) if (typeof p === 'string' && p.trim()) out.push(p.trim());
  }
  return out;
}

export function isSensitivePath(path) {
  if (typeof path !== 'string' || !path.trim()) return false;
  const normalized = path.replaceAll('\\', '/').trim();
  return SENSITIVE_PATH_PATTERNS.some(re => re.test(normalized));
}

export function isSafeReadOnlyShellCommand(args) {
  const cmd = typeof args === 'string' ? args : (args?.command ?? args?.cmd ?? args?.script);
  if (typeof cmd !== 'string') return false;
  const trimmed = cmd.trim();
  if (!trimmed || SHELL_META_RE.test(trimmed)) return false;
  if (UNSAFE_READ_ONLY_FLAGS_RE.test(trimmed)) return false;
  if (/^find(?:\s|$)/.test(trimmed)) return true;
  return SAFE_READ_ONLY_SHELL_RE.test(trimmed);
}

function collectStrings(value, out = [], depth = 0) {
  if (depth > 8 || value == null) return out;
  if (typeof value === 'string') {
    out.push(value);
    return out;
  }
  if (Array.isArray(value)) {
    for (const item of value) collectStrings(item, out, depth + 1);
    return out;
  }
  if (typeof value === 'object') {
    for (const val of Object.values(value)) collectStrings(val, out, depth + 1);
  }
  return out;
}

function patchTouchesSensitiveOrDestructive(args) {
  const texts = collectStrings(args);
  if (texts.length === 0) return true;
  const headerRe = /(?:^\*{3}\s*(?:Update|Add|Delete|Move)\s+File:\s*|^\*{3}\s*Move to:\s*|^(?:\+\+\+|---)\s+(?:[ab]\/)?)(.+)$/gim;
  for (const raw of texts) {
    if (PATCH_DESTRUCTIVE_RE.test(raw)) return true;
    headerRe.lastIndex = 0;
    let m;
    while ((m = headerRe.exec(raw)) !== null) {
      const p = m[1].trim().split(/\s+/)[0];
      if (p === '/dev/null' || isSensitivePath(p)) return true;
    }
  }
  for (const p of collectCandidatePaths(args)) {
    if (isSensitivePath(p)) return true;
  }
  return false;
}

/**
 * Policy decision for one tool invocation under Android PRoot:
 * - `'allow'`: safe to run without extra Android consent prompt
 * - `'ask'`: requires explicit user consent via approval waterfall
 * - `'deny'`: hard-blocked (mutating tools in `read-only` mode)
 */
export function policyAction(tool, args, mode) {
  if (mode === 'danger-full-access') return 'allow';
  const effectiveMode = mode === 'workspace-write' ? 'workspace-write' : 'read-only';

  if (effectiveMode === 'read-only') {
    if (READ_ONLY_TOOLS.has(tool)) return 'allow';
    if (EXEC_TOOLS.has(tool) && isSafeReadOnlyShellCommand(args)) return 'allow';
    return 'deny';
  }

  // workspace-write
  if (READ_ONLY_TOOLS.has(tool)) return 'allow';
  if (EXEC_TOOLS.has(tool)) return 'ask';
  if (DESTRUCTIVE_TOOL_RE.test(tool)) return 'ask';
  if (tool === 'fs' && DESTRUCTIVE_FS_ACTIONS.has(String(args?.action ?? args?.operation ?? '').toLowerCase())) {
    return 'ask';
  }
  if (/patch/i.test(tool)) {
    return patchTouchesSensitiveOrDestructive(args) ? 'ask' : 'allow';
  }
  if (WRITE_TOOLS.has(tool)) {
    const paths = collectCandidatePaths(args);
    if (paths.length === 0 || paths.some(isSensitivePath)) return 'ask';
    return 'allow';
  }
  // Third-party tools have no verified non-deletion contract on this deployment.
  return 'ask';
}

export function needsConsent(tool, args, mode) {
  return policyAction(tool, args, mode) !== 'allow';
}

export function apply(ctx) {
  const allowed = new WeakSet();
  const modeOf = exec => exec.agent?.ctx.get('sandboxPolicy')?.resolve({ session: exec.agent.session }).mode ?? 'read-only';
  ctx.tools.guard(exec => {
    const action = policyAction(exec.name, exec.args, modeOf(exec));
    if (action === 'allow') return;
    if (action === 'deny') return `${CONSENT} Read-only mode blocks ${exec.name} on Android.`;
    if (allowed.delete(exec)) return;
    return `${CONSENT} This operation may modify or delete files and needs your approval.`;
  });
  ctx.on('tools/pre-execute', async (exec, next) => {
    const decision = await next();
    if (decision.kind === 'deny' || decision.kind === 'cancel') return decision;
    const action = policyAction(exec.name, exec.args, modeOf(exec));
    if (action === 'allow') return decision;
    if (action === 'deny') return { kind: 'deny', reason: `${CONSENT} Read-only mode blocks ${exec.name} on Android.` };
    const approval = exec.agent?.ctx.get('approval');
    if (approval === undefined) return { kind: 'deny', reason: `${CONSENT} Approval is unavailable; the command did not run.` };
    const reason = `${CONSENT} ${exec.name}: ${safeStringify(exec.args, 2048)}`;
    const outcome = await approval.request({
      agent: exec.agent, toolName: exec.name, callId: exec.callId, signal: exec.signal, args: exec.args, reason,
      displayReason: {
        en: 'This action may change sensitive or project files. Allow this one execution?',
        ru: 'Действие может изменить чувствительные или проектные файлы. Разрешить один запуск?',
      },
    });
    if (outcome !== 'allowed-once') return { kind: 'deny', reason: `${CONSENT} Not approved; the command did not run.` };
    allowed.add(exec);
    return decision;
  });
}
