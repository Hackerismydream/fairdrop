import { describe, expect, it } from 'vitest';
import { activeAdminNav } from './adminNav';

describe('管理端导航高亮', () => {
  it('发售列表、新建、编辑都算「发售」', () => {
    expect(activeAdminNav('/admin/drops')).toBe('/admin/drops');
    expect(activeAdminNav('/admin/drops/new')).toBe('/admin/drops');
    expect(activeAdminNav('/admin/drops/7/edit')).toBe('/admin/drops');
  });

  it('某场发售的开抽检查算「开抽检查」，不算「发售」', () => {
    expect(activeAdminNav('/admin/readiness')).toBe('/admin/readiness');
    expect(activeAdminNav('/admin/drops/7/readiness')).toBe('/admin/readiness');
  });

  it('门店', () => {
    expect(activeAdminNav('/admin/stores')).toBe('/admin/stores');
  });

  it('不属于任何一项时不高亮', () => {
    expect(activeAdminNav('/admin')).toBeUndefined();
    expect(activeAdminNav('/admin/dropsx')).toBeUndefined();
  });
});
