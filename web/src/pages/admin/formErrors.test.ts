import { describe, expect, it } from 'vitest';
import { toNamePath } from './formErrors';

describe('后端字段名 → 表单字段', () => {
  it('普通字段、数组下标', () => {
    expect(toNamePath('title')).toEqual(['title']);
    expect(toNamePath('skus[0].totalQuota')).toEqual(['skus', 0, 'totalQuota']);
    expect(toNamePath('skus[12]')).toEqual(['skus', 12]);
  });
  it('认不出来的返回 null', () => {
    expect(toNamePath('')).toBeNull();
    expect(toNamePath('a..b')).toBeNull();
  });
});
