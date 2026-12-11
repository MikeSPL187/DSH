import { test } from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '../..')
const LAYOUT_KT = join(ROOT, 'runtime/host/src/main/kotlin/com/dsh/runtime/host/RuntimeLayout.kt')

function extractOsShimSource() {
  const kt = readFileSync(LAYOUT_KT, 'utf8')
  const match = kt.match(/val osShimSource = """([\s\S]*?)""".trimMargin\(\)/)
  assert.ok(match, 'osShimSource template must exist in RuntimeLayout.kt')
  return match[1]
    .split('\n')
    .map(line => line.replace(/^\s*\|/, ''))
    .join('\n')
    .trim() + '\n'
}

test('android-os-shim provides loopback and CPU fallbacks when os calls fail or return empty', t => {
  const dir = mkdtempSync(join(tmpdir(), 'dsh-os-shim-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const shimPath = join(dir, 'android-os-shim.cjs')
  const brokenOsPath = join(dir, 'break-os.cjs')
  writeFileSync(shimPath, extractOsShimSource())
  writeFileSync(
    brokenOsPath,
    [
      "'use strict'",
      "const os = require('node:os')",
      "os.networkInterfaces = () => { throw new Error('EACCES') }",
      'os.cpus = () => []',
    ].join('\n') + '\n',
  )

  const out = execFileSync(
    process.execPath,
    [
      '--require', brokenOsPath,
      '--require', shimPath,
      '-e',
      `
        const os = require('node:os')
        const ifaces = os.networkInterfaces()
        const cpus = os.cpus()
        console.log(JSON.stringify({ lo: ifaces.lo?.[0]?.address, cpuCount: cpus.length }))
      `,
    ],
    { encoding: 'utf8', env: { ...process.env, DSH_CPU_COUNT: '6' } },
  )
  const parsed = JSON.parse(out.trim())
  assert.equal(parsed.lo, '127.0.0.1')
  assert.equal(parsed.cpuCount, 6)
})
