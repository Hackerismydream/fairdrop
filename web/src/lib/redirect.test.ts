import { describe, expect, it } from 'vitest';
import { loginPath, safeRedirect } from './redirect';

describe('登录后跳回', () => {
  it('只接受站内路径', () => {
    expect(safeRedirect('/drops/1')).toBe('/drops/1');
    expect(safeRedirect('https://example.com')).toBe('/');
    expect(safeRedirect('//example.com')).toBe('/');
    expect(safeRedirect('/\\example.com')).toBe('/');
    expect(safeRedirect(null)).toBe('/');
  });

  it('登录页地址带上来源', () => {
    expect(loginPath('/drops/1?x=1')).toBe('/login?redirect=%2Fdrops%2F1%3Fx%3D1');
  });
});
