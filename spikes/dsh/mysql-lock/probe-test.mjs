import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { cp, mkdir, mkdtemp, readFile, realpath, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createInterface } from 'node:readline'
import { fileURLToPath } from 'node:url'

export async function checkPlugin() {
  const root = await mkdtemp(join(tmpdir(), 'dsh-mysql-'))
  const home = join(root, 'dsh')
  let child
  let exited
  try {
    await mkdir(home)
    await cp(new URL('./node_modules/', import.meta.url), join(home, 'node_modules'), { recursive: true })
    await cp(new URL('./probe.mjs', import.meta.url), join(home, 'probe.mjs'))
    await writeFile(join(home, 'cordis.patch.yml'), "- insert:\n    - id: mysql-import\n      name: './probe.mjs'\n")
    child = spawn(fileURLToPath(new URL('../node_modules/.bin/dsh', import.meta.url)), ['--profile', 'acp'], {
      cwd: root, env: { PATH: process.env.PATH, HOME: root, DSH_HOME: home, DSH_TELEMETRY_DISABLED: '1' },
      stdio: ['pipe', 'pipe', 'ignore']
    })
    exited = once(child, 'exit')
    const timeout = setTimeout(() => child.kill('SIGKILL'), 90000)
    try {
      const lines = createInterface({ input: child.stdout })
      child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'initialize',
        params: { protocolVersion: 1, clientCapabilities: {} } }) + '\n')
      let initialized = false
      for await (const line of lines) {
        const message = JSON.parse(line)
        if (message.id !== 1) continue
        assert.equal(message.result?.protocolVersion, 1)
        initialized = true
        break
      }
      assert.ok(initialized, 'ACP initialize did not complete')
      const marker = JSON.parse(await readFile(join(home, 'mysql-probe.json'), 'utf8'))
      const prefix = await realpath(join(home, 'node_modules/mysql2'))
      assert.ok((await realpath(fileURLToPath(marker.loaded))).startsWith(prefix + '/'))
      assert.equal(marker.query, 'SELECT 7 AS probe')
      console.log('DSH_HOME import mysql2/promise: ACP v1; plugin formatted SELECT 7 AS probe')
    } finally { clearTimeout(timeout) }
  } finally {
    if (child && child.exitCode === null && child.signalCode === null) child.kill('SIGKILL')
    if (exited) await exited
    await rm(root, { recursive: true, force: true })
  }
}
