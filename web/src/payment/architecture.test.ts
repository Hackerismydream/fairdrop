import ts from 'typescript';
import { expect, it } from 'vitest';

const sources = import.meta.glob<string>('../**/*.{ts,tsx}', { query: '?raw', import: 'default', eager: true });

it('领域与应用规则独立，HTTP 只经装配入口使用', () => {
  const violations: string[] = [];
  for (const [path, source] of Object.entries(sources)) {
    const file = new URL(path, 'file:///payment/').pathname;
    if (/\.test\.tsx?$/.test(file)) continue;
    for (const { fileName } of ts.preProcessFile(source).importedFiles) {
      const target = new URL(fileName, 'file://' + file).pathname;
      const domain = fileName.startsWith('.') && (target.startsWith('/payment/domain/') || target === '/api/types');
      const application = fileName.startsWith('.') && target.startsWith('/payment/application/');
      if (file.startsWith('/payment/domain/') && !domain ||
          file.startsWith('/payment/application/') && !(domain || application) ||
          target.startsWith('/payment/infrastructure/') && !(file.startsWith('/payment/infrastructure/') || file === '/payment/queries.ts')) {
        violations.push(`${file} → ${fileName}`);
      }
    }
  }
  expect(violations).toEqual([]);
});
