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
const SAFE_READ_ONLY_SIMPLE_CMDS = new Set([
  'pwd', 'ls', 'cat', 'head', 'tail', 'wc', 'stat', 'file', 'which',
  'whoami', 'uname', 'date', 'echo', 'rg', 'grep', 'find',
]);
const SAFE_GIT_SUBCMDS = new Set(['status', 'log', 'diff', 'show', 'branch', 'rev-parse', 'ls-files']);
const SAFE_GIT_BRANCH_FLAGS = new Set([
  '-a', '--all', '-r', '--remotes', '-v', '-vv', '--verbose', '--list',
  '--show-current', '--merged', '--no-merged', '--contains', '--no-contains',
  '--points-at', '--sort', '--format', '--color', '--no-color', '--abbrev', '--no-abbrev',
]);
const MUTATING_GIT_BRANCH_SHORT_CHARS = new Set(['d', 'D', 'm', 'M', 'c', 'C', 'u', 'f']);
const MUTATING_GIT_BRANCH_LONG_FLAGS = new Set([
  '--delete', '--move', '--copy', '--force', '--set-upstream', '--set-upstream-to',
  '--unset-upstream', '--edit-description', '--create-reflog', '--track', '--no-track',
]);

/**
 * Quote-aware POSIX shell tokenizer for read-only command validation.
 * Returns `null` on unmatched quotes or trailing escape (fail-closed).
 */
export function tokenizeShellCommand(input) {
  const tokens = [];
  let current = '';
  let inToken = false;
  let quote = null; // null | "'" | '"'
  for (let i = 0; i < input.length; i++) {
    const ch = input[i];
    if (quote === "'") {
      if (ch === "'") {
        quote = null;
      } else {
        current += ch;
      }
      inToken = true;
      continue;
    }
    if (quote === '"') {
      if (ch === '"') {
        quote = null;
      } else if (ch === '\\') {
        if (i + 1 >= input.length) return null;
        const next = input[i + 1];
        if (next === '"' || next === '\\' || next === '$' || next === '`') {
          current += next;
          i++;
        } else {
          current += ch;
        }
      } else {
        current += ch;
      }
      inToken = true;
      continue;
    }
    if (ch === "'" || ch === '"') {
      quote = ch;
      inToken = true;
      continue;
    }
    if (ch === '\\') {
      if (i + 1 >= input.length) return null;
      current += input[++i];
      inToken = true;
      continue;
    }
    if (/\s/.test(ch)) {
      if (inToken) {
        tokens.push(current);
        current = '';
        inToken = false;
      }
      continue;
    }
    current += ch;
    inToken = true;
  }
  if (quote !== null) return null;
  if (inToken) tokens.push(current);
  return tokens;
}

function isUnsafeReadOnlyToken(tok) {
  if (!tok.startsWith('-') || tok === '-' || tok === '--') return false;
  const eqIdx = tok.indexOf('=');
  const flag = eqIdx >= 0 ? tok.slice(0, eqIdx) : tok;
  if (
    flag === '-i' ||
    flag === '--in-place' ||
    flag === '-delete' ||
    flag === '-fls' ||
    flag === '--pre' ||
    flag === '--pre-glob' ||
    flag === '--output' ||
    flag === '-o'
  ) {
    return true;
  }
  if (/^-(?:exec|ok|fprint)[a-z]*$/i.test(flag)) return true;
  // Combined short flags like -io or -ofile.txt
  if (!flag.startsWith('--') && flag.length > 2 && /^-([a-zA-Z]*[io][a-zA-Z]*)$/.test(flag)) {
    return true;
  }
  return false;
}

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

function isSafeGitBranchTokens(tokens) {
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
      if (MUTATING_GIT_BRANCH_LONG_FLAGS.has(flagName)) return false;
      if (!flagName.startsWith('--') && flagName.length >= 2) {
        for (const ch of flagName.slice(1)) {
          if (MUTATING_GIT_BRANCH_SHORT_CHARS.has(ch)) return false;
        }
      }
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
  const tokens = tokenizeShellCommand(trimmed);
  if (!tokens || tokens.length === 0) return false;
  for (let i = 1; i < tokens.length; i++) {
    if (isUnsafeReadOnlyToken(tokens[i])) return false;
  }
  const head = tokens[0];
  if (head === 'git') {
    const sub = tokens[1];
    if (!sub || !SAFE_GIT_SUBCMDS.has(sub)) return false;
    if (sub === 'branch') return isSafeGitBranchTokens(tokens.slice(2));
    return true;
  }
  return SAFE_READ_ONLY_SIMPLE_CMDS.has(head);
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
  const argsOf = exec => exec?.arguments ?? exec?.args;
  const policyOf = exec => (exec?.agent?.ctx ?? ctx)?.get?.('sandboxPolicy')?.resolve?.({ session: exec?.agent?.session });
  const modeOf = exec => policyOf(exec)?.mode ?? 'read-only';
  const cwdOf = exec =>
    exec?.agent?.session?.header?.cwd ??
    exec?.agent?.session?.workdir ??
    exec?.agent?.session?.cwd ??
    policyOf(exec)?.workspaceRoot ??
    process.cwd();
  ctx.tools.guard(exec => {
    const action = policyAction(exec.name, argsOf(exec), modeOf(exec), { cwd: cwdOf(exec) });
    if (action === 'allow') return;
    if (action === 'deny') return `${CONSENT} Permission denied (sandbox): Read-only mode blocks ${exec.name} on Android.`;
    if (allowed.delete(exec)) return;
    return `${CONSENT} This operation may modify or delete files and needs your approval.`;
  });
  ctx.on('tools/pre-execute', async (exec, next) => {
    const decision = await next();
    if (decision.kind === 'deny' || decision.kind === 'cancel') return decision;
    const args = argsOf(exec);
    const action = policyAction(exec.name, args, modeOf(exec), { cwd: cwdOf(exec) });
    if (action === 'allow') return decision;
    if (action === 'deny') {
      return { kind: 'deny', reason: `${CONSENT} Permission denied (sandbox): Read-only mode blocks ${exec.name} on Android.` };
    }
    const approval = (exec?.agent?.ctx ?? ctx)?.get?.('approval');
    if (approval === undefined) return { kind: 'deny', reason: `${CONSENT} Approval is unavailable; the command did not run.` };
    const reason = `${CONSENT} ${exec.name}: ${safeStringify(args, 2048)}`;
    const outcome = await approval.request({
      agent: exec.agent, toolName: exec.name, callId: exec.callId, signal: exec.signal, args, reason,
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
