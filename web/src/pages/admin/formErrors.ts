import type { FormInstance } from 'antd';
import { ApiError } from '../../api/client';

/**
 * 把后端 400 的 errors（[{field, message}]）放到表单对应的输入框下面。
 * field 形如 "title"、"skus[0].totalQuota"；跨字段的校验（opensAtBeforeClosesAt）用 aliases 指到某个输入框。
 * 返回没对上任何输入框的提示，调用方自己展示。
 */
export function applyServerErrors<T>(
  form: FormInstance<T>,
  error: unknown,
  aliases: Record<string, string> = {},
): string[] {
  if (!(error instanceof ApiError) || error.fieldErrors.length === 0) {
    return [];
  }
  const byField = new Map<string, { name: (string | number)[]; errors: string[] }>();
  const unmatched: string[] = [];
  for (const fe of error.fieldErrors) {
    const path = toNamePath(aliases[fe.field] ?? fe.field);
    if (!path) {
      unmatched.push(fe.message);
      continue;
    }
    const key = path.join('.');
    const entry = byField.get(key) ?? { name: path, errors: [] };
    entry.errors.push(fe.message);
    byField.set(key, entry);
  }
  form.setFields([...byField.values()] as Parameters<FormInstance<T>['setFields']>[0]);
  return unmatched;
}

/** "skus[0].totalQuota" → ["skus", 0, "totalQuota"] */
export function toNamePath(field: string): (string | number)[] | null {
  if (!/^[A-Za-z_][\w]*(\[\d+\])?(\.[A-Za-z_][\w]*(\[\d+\])?)*$/.test(field)) {
    return null;
  }
  const out: (string | number)[] = [];
  for (const part of field.split('.')) {
    const m = /^([A-Za-z_]\w*)(?:\[(\d+)\])?$/.exec(part);
    if (!m) return null;
    out.push(m[1] ?? part);
    if (m[2] !== undefined) out.push(Number(m[2]));
  }
  return out;
}
