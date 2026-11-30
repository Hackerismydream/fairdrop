import mysql from 'mysql2/promise'
import { writeFileSync } from 'node:fs'
import { join } from 'node:path'

export function apply() {
  // This marker is written only when Cordis actually activates the DSH_HOME plugin.
  writeFileSync(join(process.env.DSH_HOME, 'mysql-probe.json'), JSON.stringify({
    loaded: import.meta.resolve('mysql2/promise'),
    query: mysql.format('SELECT ? AS probe', [7])
  }))
}
