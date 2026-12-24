import type { Skin } from './types';

/**
 * 自动收集 src/skins/ 下的外壳文件（除了 index、types 和测试）。加外壳只加一个文件。
 * 后端 GET /api/skin 回的 id 在这里找不到时，退回默认外壳，并在页脚说明。
 */
const modules = import.meta.glob<{ default: Skin }>(['./*.ts', '!./index.ts', '!./types.ts', '!./*.test.ts'], {
  eager: true,
});

export const DEFAULT_SKIN_ID = 'trendy-toy';

export const skins: Readonly<Record<string, Skin>> = Object.fromEntries(
  Object.values(modules).map((m) => [m.default.id, m.default]),
);

export function resolveSkin(id: string | undefined): { skin: Skin; matched: boolean } {
  const found = id ? skins[id] : undefined;
  if (found) {
    return { skin: found, matched: true };
  }
  const fallback = skins[DEFAULT_SKIN_ID];
  if (!fallback) {
    throw new Error(`缺少默认外壳文件 src/skins/${DEFAULT_SKIN_ID}.ts`);
  }
  return { skin: fallback, matched: false };
}

export type { Skin } from './types';
