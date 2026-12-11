import { existsSync } from 'node:fs'
import { resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

const REPO_ROOT = resolve(fileURLToPath(new URL('../../..', import.meta.url)))

export function resolveAgentDir() {
  const candidates = [
    process.env.DSH_AGENT_DIR,
    resolve(REPO_ROOT, 'out/agent-src'),
    resolve(REPO_ROOT, '../DSH-agent'),
    resolve(REPO_ROOT, 'agent'),
  ].filter(Boolean)
  for (const dir of candidates) {
    if (existsSync(resolve(dir, 'packages'))) return dir
  }
  throw new Error(
    `DSH-agent source tree not found. Checked: ${candidates.join(', ')}. ` +
    'Run `python3 -I infra/agent/fetch-pinned-agent.py out/agent-src` or set DSH_AGENT_DIR.',
  )
}

export function agentModuleUrl(relativePath) {
  return pathToFileURL(resolve(resolveAgentDir(), relativePath)).href
}
