import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

// Direct Node and Vitest invocations must pass the same preflight as the contract runner.
execFileSync(fileURLToPath(new URL('../../scripts/test-instance.py', import.meta.url)),
  ['--cs-contract', process.env.FAIRDROP_CS_DB_NAME ?? ''], { stdio: ['ignore', 'ignore', 'inherit'] });
