/** Android deployment policy. A guard prevents other waterfall listeners bypassing consent. */
import fs from 'node:fs';
import path from 'node:path';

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
  /(?:^|\/)\.dsh(?:\/|$)/i,
  /(?:^|\/)\.claude(?:\/|$)/i,
  /(?:^|\/)\.agents(?:\/|$)/i,
  /(?:^|\/)\.mcp\.json$/i,
  /(?:^|\/)\.github\/workflows(?:\/|$)/i,
  /(?:^|\/)\.env(?:\..+)?$/i,
  /(?:^|\/)(?:build\.gradle(?:\.kts)?|settings\.gradle(?:\.kts)?|gradle\.properties|gradlew(?:\.bat)?)$/i,
  /(?:^|\/)(?:makefile|cmakelists\.txt|dockerfile|docker-compose\.ya?ml|package\.json|pnpm-lock\.yaml|package-lock\.json|cargo\.toml|pyproject\.toml|setup\.py)$/i,
  /\.(?:sh|bash|zsh|ps1|bat|cmd)$/i,
];

const SHELL_META_RE = /[\n\r;|&`<>]|(?:\$\()|\$\{/;
const SAFE_READ_ONLY_SHELL_RE = /^(?:pwd|ls|cat|head|tail|wc|stat|file|which|whoami|uname|date|echo|rg|grep|git\s+(?:status|log|diff|show|branch|rev-parse|ls-files))(?:\s|$)/;
const UNSAFE_READ_ONLY_FLAGS_RE = /(?:^|\s)(?:-i\b|--in-place(?:=|\s|$)|-exec\w*\b|-delete\b|-ok\w*\b|-fprint\w*\b|-fls\b|--pre(?:=|\s|$)|--pre-glob(?:=|\s|$)|--output(?:=|\s|$)|-o\b)/;
const SAFE_GIT_BRANCH_FLAGS = new Set([
  '-a', '--all', '-r', '--remotes', '-v', '-vv', '--verbose', '--list',
  '--show-current', '--merged', '--no-merged', '--contains', '--no-contains',
  '--points-at', '--sort', '--format', '--color', '--no-color', '--abbrev', '--no-abbrev',
]);
const MUTATING_GIT_BRANCH_FLAGS_RE = /(?:^|\s)(?:-[dDmMcCuf]\b|-[a-zA-Z]*[dDmMcCuf][a-zA-Z]*\b|--delete\b|--move\b|--copy\b|--force\b|--set-upstream(?:-to)?(?:=|\s|$)|--unset-upstream\b|--edit-description\b|--create-reflog\b|--track(?:=|\s|$)|--no-track\b)/;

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

function matchesSensitivePattern(rawPath) {
  const normalized = path.posix.normalize(rawPath.replaceAll('\\', '/').trim());
  return SENSITIVE_PATH_PATTERNS.some(re => re.test(normalized));
}

function resolveWithExistingAncestor(candidatePath) {
  try {
    return fs.realpathSync(candidatePath);
  } catch {
    const tail = [];
    let current = candidatePath;
    for (let depth = 0; depth < 64; depth++) {
      const parent = path.dirname(current);
      if (parent === current) break;
      tail.unshift(path.basename(current));
      current = parent;
      try {
        const realParent = fs.realpathSync(current);
        return path.join(realParent, ...tail);
      } catch {
        // continue walking upward
      }
    }
    return null;
  }
}

export function isSensitivePath(candidate, cwd) {
  if (typeof candidate !== 'string' || !candidate.trim()) return false;
  const trimmed = candidate.trim();
  if (matchesSensitivePattern(trimmed)) return true;
  const base = typeof cwd === 'string' && cwd.trim() ? cwd.trim() : process.cwd();
  const full = path.isAbsolute(trimmed) ? trimmed : path.resolve(base, trimmed);
  if (matchesSensitivePattern(full)) return true;
  const resolved = resolveWithExistingAncestor(full);
  if (resolved && matchesSensitivePattern(resolved)) return true;
  return false;
}

function isSafeGitBranchCommand(trimmed) {
  if (MUTATING_GIT_BRANCH_FLAGS_RE.test(trimmed)) return false;
  const tokens = trimmed.split(/\s+/).slice(2); // after `git branch`
  let expectFlagValue = false;
  let explicitListMode = false;
  for (const tok of tokens) {
    if (expectFlagValue) {
      expectFlagValue = false;
      continue;
    }
    if (tok === '--list' || tok === '-l') {
      explicitListMode = true;
      continue;
    }
    if (tok.startsWith('-')) {
      const eqIdx = tok.indexOf('=');
      const flagName = eqIdx >= 0 ? tok.slice(0, eqIdx) : tok;
      if (!SAFE_GIT_BRANCH_FLAGS.has(flagName)) return false;
      if (eqIdx < 0 && (flagName === '--contains' || flagName === '--no-contains' || flagName === '--points-at' || flagName === '--sort' || flagName === '--format' || flagName === '--merged' || flagName === '--no-merged')) {
        expectFlagValue = true;
      }
      continue;
    }
    // Positional argument without --list creates a branch in `git branch <name>`.
    if (!explicitListMode) return false;
  }
  return true;
}

export function isSafeReadOnlyShellCommand(args) {
  const cmd = typeof args === 'string' ? args : (args?.command ?? args?.cmd ?? args?.script);
  if (typeof cmd !== 'string') return false;
  const trimmed = cmd.trim();
  if (!trimmed || SHELL_META_RE.test(trimmed)) return false;
  if (UNSAFE_READ_ONLY_FLAGS_RE.test(trimmed)) return false;
  if (/^git\s+branch(?:\s|$)/.test(trimmed)) return isSafeGitBranchCommand(trimmed);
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

function patchTouchesSensitiveOrDestructive(args, cwd) {
  const texts = collectStrings(args);
  if (texts.length === 0) return true;
  const headerRe = /(?:^\*{3}\s*(?:Update|Add|Delete|Move)\s+File:\s*|^\*{3}\s*Move to:\s*|^(?:\+\+\+|---)\s+(?:[ab]\/)?)(.+)$/gim;
  for (const raw of texts) {
    if (PATCH_DESTRUCTIVE_RE.test(raw)) return true;
    headerRe.lastIndex = 0;
    let m;
    while ((m = headerRe.exec(raw)) !== null) {
      const p = m[1].trim().split(/\s+/)[0];
      if (p === '/dev/null' || isSensitivePath(p, cwd)) return true;
    }
  }
  for (const p of collectCandidatePaths(args)) {
    if (isSensitivePath(p, cwd)) return true;
  }
  return false;
}

/**
 * Policy decision for one tool invocation under Android PRoot:
 * - `'allow'`: safe to run without extra Android consent prompt
 * - `'ask'`: requires explicit user consent via approval waterfall
 * - `'deny'`: hard-blocked (mutating tools in `read-only` mode)
 */
export function policyAction(tool, args, mode, options) {
  if (mode === 'danger-full-access') return 'allow';
  const effectiveMode = mode === 'workspace-write' ? 'workspace-write' : 'read-only';
  const cwd = options?.cwd;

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
    return patchTouchesSensitiveOrDestructive(args, cwd) ? 'ask' : 'allow';
  }
  if (WRITE_TOOLS.has(tool)) {
    const paths = collectCandidatePaths(args);
    if (paths.length === 0 || paths.some(p => isSensitivePath(p, cwd))) return 'ask';
    return 'allow';
  }
  // Third-party tools have no verified non-deletion contract on this deployment.
  return 'ask';
}

export function needsConsent(tool, args, mode, options) {
  return policyAction(tool, args, mode, options) !== 'allow';
}

export function apply(ctx) {
  const allowed = new WeakSet();
  const modeOf = exec => exec.agent?.ctx.get('sandboxPolicy')?.resolve({ session: exec.agent.session }).mode ?? 'read-only';
  const cwdOf = exec => exec.agent?.session?.workdir ?? exec.agent?.session?.cwd ?? process.cwd();
  ctx.tools.guard(exec => {
    const action = policyAction(exec.name, exec.args, modeOf(exec), { cwd: cwdOf(exec) });
    if (action === 'allow') return;
    if (action === 'deny') return `${CONSENT} Read-only mode blocks ${exec.name} on Android.`;
    if (allowed.delete(exec)) return;
    return `${CONSENT} This operation may modify or delete files and needs your approval.`;
  });
  ctx.on('tools/pre-execute', async (exec, next) => {
    const decision = await next();
    if (decision.kind === 'deny' || decision.kind === 'cancel') return decision;
    const action = policyAction(exec.name, exec.args, modeOf(exec), { cwd: cwdOf(exec) });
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
