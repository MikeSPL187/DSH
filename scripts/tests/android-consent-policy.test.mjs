import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { apply, isSafeReadOnlyShellCommand, isSensitivePath, needsConsent, policyAction } from '../../app/src/main/assets/rootfs-patches/android-consent-policy.mjs';

test('arbitrary code needs consent even when the command hides deletion in Python', () => {
  for (const tool of ['bash', 'python', 'node', 'run_code', 'terminal_send']) {
    assert.equal(needsConsent(tool, { command: "python3 -c 'import os; os.unlink(\"fib.py\")'" }, 'workspace-write'), true);
    assert.equal(policyAction(tool, { command: "python3 -c 'import os; os.unlink(\"fib.py\")'" }, 'workspace-write'), 'ask');
  }
  assert.equal(needsConsent('read_file', { path: 'fib.py' }, 'workspace-write'), false);
});

test('read-only mode allows safe read tools/commands and hard-denies mutating or chained commands', () => {
  assert.equal(policyAction('read_file', { path: 'src/a.kt' }, 'read-only'), 'allow');
  assert.equal(policyAction('bash', { command: 'git status' }, 'read-only'), 'allow');
  assert.equal(policyAction('bash', { command: 'git branch' }, 'read-only'), 'allow');
  assert.equal(policyAction('bash', { command: 'git branch -a --show-current' }, 'read-only'), 'allow');
  assert.equal(policyAction('bash', { command: 'git branch --list feature/*' }, 'read-only'), 'allow');
  assert.equal(policyAction('bash', { command: 'ls -la src' }, 'read-only'), 'allow');
  assert.equal(policyAction('bash', { command: 'find src -name "*.kt"' }, 'read-only'), 'allow');

  assert.equal(policyAction('write', { path: 'src/a.kt' }, 'read-only'), 'deny');
  assert.equal(policyAction('edit', { path: 'src/a.kt' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'git status && rm -rf src' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'find . -delete' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'find . -fprint /tmp/out' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'find . -fprintf /tmp/out "%p"' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'find . -fls /tmp/out' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'find . -exec sh -c id {} +' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'find . -okdir rm {} +' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'rg --pre sh foo' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'rg --pre=sh foo' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'rg --pre-glob="*.txt" foo' }, 'read-only'), 'deny');
  // Quote- and backslash-obfuscated unsafe flags must be caught by the tokenizer.
  assert.equal(policyAction('bash', { command: 'rg "--pre=sh" foo' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: "rg '--pre=sh' foo" }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'rg --p\\re=sh foo' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'find . "-delete"' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: "find . '-exec' sh -c id {} +" }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'git branch "-D" old' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', { command: 'ls "unclosed' }, 'read-only'), 'deny');
  for (const branchCmd of [
    'git branch -d old',
    'git branch -D old',
    'git branch -m old new',
    'git branch -M old new',
    'git branch -c a b',
    'git branch -C a b',
    'git branch -Df old',
    'git branch --delete old',
    'git branch new-branch',
  ]) {
    assert.equal(policyAction('bash', { command: branchCmd }, 'read-only'), 'deny', `expected deny for: ${branchCmd}`);
  }
  assert.equal(policyAction('bash', { command: 'cat a > b' }, 'read-only'), 'deny');
  assert.equal(policyAction('bash', {}, 'read-only'), 'deny');
  assert.equal(isSafeReadOnlyShellCommand({ command: 'echo hi > out.txt' }), false);
});

test('workspace-write asks consent for sensitive paths, symlinks, and destructive patches', () => {
  assert.equal(policyAction('write', { path: 'src/Main.kt' }, 'workspace-write'), 'allow');
  for (const sensitive of [
    '.git/config', 'sub/.git/hooks/pre-commit', '.dsh/hooks.json', '.claude/settings.json',
    '.agents/worktrees/w1', '.mcp.json', 'app/build.gradle.kts', 'Makefile', 'package.json',
    'deploy.sh', '.env.production', '.github/workflows/ci.yml',
  ]) {
    assert.equal(isSensitivePath(sensitive), true, `expected sensitive: ${sensitive}`);
    assert.equal(policyAction('write', { path: sensitive }, 'workspace-write'), 'ask', `write ${sensitive}`);
    assert.equal(policyAction('edit', { file_path: sensitive }, 'workspace-write'), 'ask', `edit ${sensitive}`);
  }
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'dsh-consent-'));
  try {
    fs.mkdirSync(path.join(tmpDir, '.dsh'), { recursive: true });
    fs.writeFileSync(path.join(tmpDir, '.dsh', 'hooks.json'), '{}');
    fs.symlinkSync(path.join(tmpDir, '.dsh', 'hooks.json'), path.join(tmpDir, 'harmless.txt'));
    fs.symlinkSync(path.join(tmpDir, '.dsh'), path.join(tmpDir, 'link-dir'));
    assert.equal(isSensitivePath('harmless.txt', tmpDir), true);
    assert.equal(policyAction('write', { path: 'harmless.txt' }, 'workspace-write', { cwd: tmpDir }), 'ask');
    assert.equal(policyAction('write', { path: 'link-dir/new-hook.json' }, 'workspace-write', { cwd: tmpDir }), 'ask');
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
  assert.equal(policyAction('write', {}, 'workspace-write'), 'ask');
  assert.equal(policyAction('apply_patch', { patch: '*** Update File: src/A.kt\n@@ -1 +1 @@\n-a\n+b' }, 'workspace-write'), 'allow');
  assert.equal(policyAction('apply_patch', { patch: '*** Update File: src/A.kt\n*** Move to: src/B.kt\n@@ -1 +1 @@' }, 'workspace-write'), 'ask');
  assert.equal(policyAction('apply_patch', { patch: '--- a/foo.txt\n+++ /dev/null\n@@ -1 +0,0 @@\n-old' }, 'workspace-write'), 'ask');
  assert.equal(policyAction('apply_patch', { patch: '*** Delete File: src/A.kt' }, 'workspace-write'), 'ask');
  assert.equal(policyAction('apply_patch', { patch: '*** Update File: .git/config\n@@ -1 +1 @@' }, 'workspace-write'), 'ask');
  assert.equal(policyAction('apply_patch', { patch: '*** Update File: .dsh/hooks.json\n@@ -1 +1 @@' }, 'workspace-write'), 'ask');
});

for (const outcome of ['allowed-once', 'rejected', 'unavailable', 'cancelled']) {
  test(`the execution guard respects ${outcome} and consumes a grant once`, async () => {
    let guard, listener, asks = 0;
    const services = {
      sandboxPolicy: { resolve: () => ({ mode: 'workspace-write' }) },
      approval: { request: async () => { asks++; return outcome; } },
    };
    const ctx = { tools: { guard: fn => { guard = fn; } }, on: (_, fn) => { listener = fn; } };
    apply(ctx);
    const exec = { name: 'bash', args: { command: 'rm fib.py' }, callId: 'c1', agent: { ctx: { get: name => services[name] }, session: {} } };
    assert.match(guard(exec), /android-consent-required/);
    const decision = await listener(exec, async () => ({ kind: 'allow' }));
    assert.equal(asks, 1);
    assert.equal(decision.kind, outcome === 'allowed-once' ? 'allow' : 'deny');
    if (outcome === 'allowed-once') assert.equal(guard(exec), undefined);
    assert.match(guard(exec), /android-consent-required/);
  });
}

test('read-only mode denies mutating tool without prompting approval', async () => {
  let guard, listener, asks = 0;
  const services = {
    sandboxPolicy: { resolve: () => ({ mode: 'read-only', workspaceRoot: '/workspace' }) },
    approval: { request: async () => { asks++; return 'allowed-once'; } },
  };
  const ctx = { tools: { guard: fn => { guard = fn; } }, on: (_, fn) => { listener = fn; } };
  apply(ctx);
  const exec = { name: 'write', args: { path: 'a.txt' }, callId: 'c2', agent: { ctx: { get: name => services[name] }, session: {} } };
  const guardReason = guard(exec);
  assert.match(guardReason, /Read-only mode blocks/);
  assert.match(guardReason, /sandbox|denied|not permitted/i);
  assert.doesNotMatch(guardReason, /android-consent-required/);
  const decision = await listener(exec, async () => ({ kind: 'allow' }));
  assert.equal(asks, 0);
  assert.equal(decision.kind, 'deny');
  assert.match(decision.reason, /sandbox|denied|not permitted/i);
  assert.doesNotMatch(decision.reason, /android-consent-required/);

  // Real DSH-agent ToolExecution passes parsed args in `exec.arguments` and cwd in `session.header.cwd`.
  const safeExec = {
    name: 'bash',
    arguments: { command: 'git status' },
    callId: 'c3',
    agent: { ctx: { get: name => services[name] }, session: { header: { cwd: '/workspace' } } },
  };
  assert.equal(guard(safeExec), undefined);
  assert.equal((await listener(safeExec, async () => ({ kind: 'allow' }))).kind, 'allow');

  const mutatingExec = {
    name: 'bash',
    arguments: { command: 'touch qa-readonly-probe.txt' },
    callId: 'c4',
    agent: { ctx: { get: name => services[name] }, session: { header: { cwd: '/workspace' } } },
  };
  const mutDecision = await listener(mutatingExec, async () => ({ kind: 'allow' }));
  assert.equal(mutDecision.kind, 'deny');
  assert.match(mutDecision.reason, /sandbox|denied|not permitted/i);
  assert.doesNotMatch(mutDecision.reason, /android-consent-required/);
  assert.equal(asks, 0);
});
