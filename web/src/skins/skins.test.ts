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

  it('球鞋外壳：SKU 叫鞋码，给用户看的文案里没有潮玩的说法', () => {
    const { skin, matched } = resolveSkin('sneaker');
    expect(matched).toBe(true);
    expect(skin.label).toBe('球鞋');
    expect(skin.copy.skuNoun).toBe('鞋码');
    const text = JSON.stringify({ brand: skin.brand, copy: skin.copy });
    expect(text).not.toMatch(/潮玩|款式/);
    expect(skin.art.photos?.length).toBeGreaterThan(0);
    expect(skins['trendy-toy']?.art.photos).toBeUndefined();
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
