// Test-only synchronization point immediately before the kernel checks the Java parent.
import { existsSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const home = process.env.DSH_HOME;
const kernelKill = process.kill.bind(process);
const clock = new Int32Array(new SharedArrayBuffer(4));
process.kill = (pid, signal) => {
  if (pid === Number(process.env.FAIRDROP_CS_JAVA_PID) && signal === 0 && existsSync(join(home, 'arm'))) {
    writeFileSync(join(home, 'before-probe'), '');
    const deadline = Date.now() + 8000;
    while (!existsSync(join(home, 'release-probe')) && Date.now() < deadline) Atomics.wait(clock, 0, 0, 5);
    writeFileSync(join(home, 'probe-at'), String(Date.now()));
  }
  return kernelKill(pid, signal);
};
