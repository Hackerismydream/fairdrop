import { test } from 'node:test';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { fileURLToPath } from 'node:url';

test('a Java parent observes two real Node writers fencing a stale handle', { timeout: 20000 }, async () => {
  await promisify(execFile)(
    'java',
    [
      fileURLToPath(new URL('FenceProcesses.java', import.meta.url)),
      process.execPath,
      fileURLToPath(new URL('lease-worker.mjs', import.meta.url)),
    ],
    { timeout: 17000 },
  );
});
