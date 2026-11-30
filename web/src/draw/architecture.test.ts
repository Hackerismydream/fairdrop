import { expect, it } from 'vitest';
import ts from 'typescript';

// 检查真实的模块导入，包含类型导入。路径相对 src，与本机工作区无关。
const sources = import.meta.glob<string>('../**/*.{ts,tsx}', { query: '?raw', import: 'default', eager: true });

it('领域规则独立，application 和模块外部都经装配入口访问 HTTP 实现', () => {
  const violations: string[] = [];
  for (const [key, source] of Object.entries(sources)) {
    const file = new URL(key, 'file:///draw/').pathname;
    if (/\.test\.tsx?$/.test(file)) continue;
    for (const imported of ts.preProcessFile(source).importedFiles) {
      const name = imported.fileName;
      const target = new URL(name, 'file://' + file).pathname;
      if (file.startsWith('/draw/domain/') && !(name.startsWith('.') && target.startsWith('/draw/domain/'))) {
        violations.push(`${file} → ${name}`);
      }
      if (target.startsWith('/draw/infrastructure/') && !file.startsWith('/draw/infrastructure/') && file !== '/draw/queries.ts') {
        violations.push(`${file} → ${name}`);
      }
    }
  }
  expect(violations).toEqual([]);
});
