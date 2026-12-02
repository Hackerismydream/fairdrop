import { api, apiRequest, type ApiResult } from './client';
import { getSessionVersion } from './session';
import { recordServerTime } from '../lib/serverClock';
import type {
  DrawReadiness,
  Drop,
  DropForm,
  DropList,
  DropStatus,
  Eligibility,
  LoginResponse,
  Me,
  MyRegistration,
  MyRegistrationPage,
  PageResult,
  RegisterResponse,
  SendCodeResponse,
  SkinInfo,
  Store,
  StoreForm,
} from './types';

export const queryKeys = {
  skin: ['skin'] as const,
  me: ['me'] as const,
  currentMe: () => ['me', getSessionVersion()] as const,
  drops: ['drops'] as const,
  eligibility: (dropId: number, userId: number | undefined) => ['eligibility', dropId, userId] as const,
  myRegistration: (dropId: number) => ['my-registration', dropId] as const,
  /** 所有「我的登记」：每场发售的 /me 和列表都在这个前缀下，登记以后一起失效 */
  myRegistrations: ['my-registration'] as const,
  myRegistrationList: ['my-registration', 'list'] as const,
  adminStores: (name: string, page: number, size: number) => ['admin', 'stores', name, page, size] as const,
  adminStoresAll: ['admin', 'stores'] as const,
  adminDrops: (status: DropStatus | undefined, page: number, size: number) =>
    ['admin', 'drops', status ?? 'ALL', page, size] as const,
  adminDropsAll: ['admin', 'drops'] as const,
  adminDrop: (id: number) => ['admin', 'drop', id] as const,
  readiness: (id: number) => ['admin', 'readiness', id] as const,
};

// ---------- 公开 ----------

export const fetchSkin = (signal?: AbortSignal) => api.get<SkinInfo>('/api/skin', signal);

/** 发售列表。顺带校准服务端时钟：倒计时以服务端时间为准。 */
export async function fetchDrops(signal?: AbortSignal): Promise<DropList> {
  const sentAt = Date.now();
  const list = await api.get<DropList>('/api/drops', signal);
  recordServerTime(list.serverTime, sentAt, Date.now());
  return list;
}

export async function fetchDrop(id: number, signal?: AbortSignal) {
  const sentAt = Date.now();
  const detail = await api.get<{ serverTime: string; drop: Drop }>(`/api/drops/${id}`, signal);
  recordServerTime(detail.serverTime, sentAt, Date.now());
  return detail.drop;
}

// ---------- 登录 ----------

export const sendCode = (phone: string) => api.post<SendCodeResponse>('/api/auth/code', { phone });
export const login = (phone: string, code: string) => api.post<LoginResponse>('/api/auth/login', { phone, code });
export const logout = () => api.post<void>('/api/auth/logout');
export const fetchMe = (signal?: AbortSignal) => api.get<Me>('/api/users/me', signal);
export const bindRealName = (realName: string, idNumber: string) =>
  api.post<Me>('/api/users/me/real-name', { realName, idNumber });

// ---------- 登记 ----------

export const fetchEligibility = (dropId: number, signal?: AbortSignal) =>
  api.get<Eligibility>(`/api/drops/${dropId}/eligibility`, signal);

/** 200 和 202 都算请求成功，要靠 status 区分：调用方拿到的是 HTTP 状态码和响应体。 */
export const register = (dropId: number, skuId: number, signal?: AbortSignal): Promise<ApiResult<RegisterResponse>> =>
  apiRequest<RegisterResponse>(`/api/drops/${dropId}/registrations`, { method: 'POST', body: { skuId }, signal });

export const fetchMyRegistration = (dropId: number, signal?: AbortSignal) =>
  api.get<MyRegistration>(`/api/drops/${dropId}/registrations/me`, signal);

/** 「我的登记」列表：库里的行，落库时间新的在前。page 从 1 开始，size 最大 50。 */
export function fetchMyRegistrations(page: number, size: number, signal?: AbortSignal) {
  const q = new URLSearchParams({ page: String(page), size: String(size) });
  return api.get<MyRegistrationPage>(`/api/users/me/registrations?${q.toString()}`, signal);
}

// ---------- 管理端：门店 ----------

export function fetchAdminStores(name: string, page: number, size: number, signal?: AbortSignal) {
  const q = new URLSearchParams({ page: String(page), size: String(size) });
  if (name.trim()) {
    q.set('name', name.trim());
  }
  return api.get<PageResult<Store>>(`/api/admin/stores?${q.toString()}`, signal);
}

export const createStore = (form: StoreForm) => api.post<Store>('/api/admin/stores', form);
export const updateStore = (id: number, form: StoreForm) => api.put<Store>(`/api/admin/stores/${id}`, form);
export const disableStore = (id: number) => api.post<Store>(`/api/admin/stores/${id}/disable`);
export const enableStore = (id: number) => api.post<Store>(`/api/admin/stores/${id}/enable`);

// ---------- 管理端：发售 ----------

export function fetchAdminDrops(status: DropStatus | undefined, page: number, size: number, signal?: AbortSignal) {
  const q = new URLSearchParams({ page: String(page), size: String(size) });
  if (status) {
    q.set('status', status);
  }
  return api.get<PageResult<Drop>>(`/api/admin/drops?${q.toString()}`, signal);
}

export const fetchAdminDrop = (id: number, signal?: AbortSignal) => api.get<Drop>(`/api/admin/drops/${id}`, signal);
export const createDraft = (form: DropForm) => api.post<Drop>('/api/admin/drops', form);
export const updateDraft = (id: number, form: DropForm) => api.put<Drop>(`/api/admin/drops/${id}`, form);
export const publishDrop = (id: number) => api.post<Drop>(`/api/admin/drops/${id}/publish`);
export const cancelDrop = (id: number, reason?: string) => api.post<Drop>(`/api/admin/drops/${id}/cancel`, reason ? { reason } : undefined);
export const fetchReadiness = (id: number, signal?: AbortSignal) =>
  api.get<DrawReadiness>(`/api/admin/drops/${id}/draw-readiness`, signal);
