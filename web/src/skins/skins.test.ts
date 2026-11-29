import { describe, expect, it } from 'vitest';
import { DEFAULT_SKIN_ID, resolveSkin, skins } from './index';

describe('外壳', () => {
  it('自动收进了 trendy-toy', () => {
    expect(Object.keys(skins)).toContain('trendy-toy');
    expect(skins['trendy-toy']?.label).toBe('潮玩');
  });

  it('按后端的 id 找；找不到退回默认外壳并标出来', () => {
    expect(resolveSkin('trendy-toy')).toMatchObject({ matched: true });
    const fallback = resolveSkin('concert');
    expect(fallback.matched).toBe(false);
    expect(fallback.skin.id).toBe(DEFAULT_SKIN_ID);
  });

  it('每个外壳浅色深色都有主色和圆角', () => {
    for (const skin of Object.values(skins)) {
      for (const scheme of ['light', 'dark'] as const) {
        expect(skin.theme[scheme].colorPrimary, `${skin.id} ${scheme}`).toMatch(/^#[0-9a-f]{6}$/i);
        expect(skin.theme[scheme].borderRadius).toBeGreaterThan(0);
        expect(skin.art[scheme].coverGradients.length).toBeGreaterThan(0);
      }
    }
  });
});
