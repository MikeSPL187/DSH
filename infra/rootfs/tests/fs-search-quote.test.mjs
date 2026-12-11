// G-52: команды find/grep для Android-поиска строятся отдельными элементами argv без оболочки,
// а корень поиска с ведущим «-» превращается в «./-…», чтобы не стать опцией find/grep.
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { agentModuleUrl } from './agent-source.mjs'

const {
  searchRootArgument,
  buildAndroidGlobCommand,
  buildAndroidGrepCommand,
} = await import(agentModuleUrl('packages/fs/tool-fs-search/src/android.ts'))

test('option-like roots become relative paths', () => {
  for (const [input, expected] of [['-delete', './-delete'], ['src', 'src'], ['.', '.'], ['/workspace/a', '/workspace/a']]) {
    assert.equal(searchRootArgument(input), expected)
  }
})

test('hostile patterns stay literal argv elements with -- separator', () => {
  const hostile = ['x$(echo PWNED)', '`echo PWNED`', "a'b", 'a"b$HOME', 'a\\b', '-e', '\n;echo PWNED']
  for (const value of hostile) {
    const grepCmd = buildAndroidGrepCommand({ pattern: value, path: '-delete' })
    assert.equal(grepCmd[0], '/usr/bin/grep')
    assert.equal(grepCmd.at(-3), value)
    assert.equal(grepCmd.at(-2), '--')
    assert.equal(grepCmd.at(-1), './-delete')

    const globCmd = buildAndroidGlobCommand({ pattern: value, path: '-exec' })
    assert.equal(globCmd[0], '/usr/bin/find')
    assert.equal(globCmd[1], './-exec')
    assert.equal(globCmd.at(-1), value)
  }
})
