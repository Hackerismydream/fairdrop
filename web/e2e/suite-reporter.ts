import { writeFile } from 'node:fs/promises';
import type { FullConfig, FullResult, Reporter, Suite } from '@playwright/test/reporter';

/** Emit the same identities for discovery and execution, without tokens or attachments. */
export default class SuiteReporter implements Reporter {
  private suite!: Suite;
  private readonly file: string;

  constructor(options: { file: string }) {
    this.file = options.file;
  }

  onBegin(_config: FullConfig, suite: Suite) {
    this.suite = suite;
  }

  async onEnd(result: FullResult) {
    const tests = this.suite.allTests();
    const inventory = process.env.FAIRDROP_BROWSER_INVENTORY === '1';
    const rows = tests.map(test => {
      const states = test.results.map(attempt => attempt.status);
      const passed = test.expectedStatus === 'passed' && states.length === 1 && states[0] === 'passed';
      const name = test.titlePath().filter(Boolean).join(' › ');
      if (!inventory && !passed) console.error(`${name}: expected=${test.expectedStatus}, actual=${states.join(',')}`);
      return { name: test.id + ' ' + name, passed };
    });
    await writeFile(this.file, rows.map(row => row.name).sort().join('\n') + '\n', { flag: 'wx' });
    if (result.status !== 'passed' || !rows.length || (!inventory && rows.some(row => !row.passed))) {
      return { status: 'failed' as const };
    }
  }
}
