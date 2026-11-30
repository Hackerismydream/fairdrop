// 后端接口的返回结构。字段名和后端 record 一一对应；后端开了 non_null，值为 null 的字段不出现，所以都写成可选。
// 时间都是业务时区（Asia/Shanghai）的本地时间字符串，不带时区，比如 "2026-11-29T08:34:05.47495"。

import type { DrawResult } from '../draw/domain/draw';

export type DropStatus = 'DRAFT' | 'PUBLISHED' | 'DRAWN' | 'CANCELLED';
export type DropPhase = 'UPCOMING' | 'OPEN' | 'CLOSED' | 'UNAVAILABLE';

export interface Sku {
  id: number;
  name: string;
  totalQuota: number;
  priceCents: number;
}

export interface Drop {
  id: number;
  title: string;
  skin: string;
  status: DropStatus;
  phase: DropPhase;
  opensAt: string;
  closesAt: string;
  drawAt: string;
  paymentWindowMinutes: number;
  skus: Sku[];
}

export interface DropList {
  serverTime: string;
  drops: Drop[];
}

export type UserRole = 'USER' | 'ADMIN';

export interface Me {
  id: number;
  nickname: string;
  role: UserRole;
  /** 打过码的手机号，比如 138****0000 */
  phone: string;
  realNameVerified: boolean;
}

export interface SendCodeResponse {
  cooldownSeconds: number;
  expiresInSeconds: number;
  /** 只有 dev 环境才有 */
  devCode?: string;
  devNotice?: string;
}

export interface LoginResponse {
  token: string;
  expiresInSeconds: number;
  user: Me;
}

export interface Eligibility {
  dropId: number;
  skin: string;
  eligible: boolean;
  reasonCode?: string;
  message?: string;
}

export type RegistrationStatus = 'REGISTERED' | 'ALREADY_REGISTERED' | 'PROCESSING' | 'NOT_REGISTERED';

/** POST /api/drops/{id}/registrations 的 200 / 202 响应体。核对模式下的 202 没有 skuId 和 acceptedAt。 */
export interface RegisterResponse {
  status: RegistrationStatus;
  message: string;
  dropId: number;
  skuId?: number;
  acceptedAt?: string;
}

/** GET /api/drops/{id}/registrations/me，以数据库为准。 */
export interface MyRegistration {
  dropId: number;
  status: RegistrationStatus;
  skuId?: number;
  acceptedAt?: string;
  message: string;
  /** 这场发售正在核对（Redis 切过主或重启过）。旧版后端没有这个字段 */
  verifying?: boolean;
}

/** GET /api/users/me/registrations 的一项：库里的一行登记。以后加的字段（抽签结果等）都是可选的。 */
export interface MyRegistrationItem {
  entryRef?: string;
  drawResult?: DrawResult;
  dropId: number;
  dropTitle: string;
  /** PUBLISHED、DRAWN 或 CANCELLED */
  dropStatus: DropStatus;
  /** 服务端按它的时钟现算的登记阶段，取消的是 UNAVAILABLE */
  phase: DropPhase;
  skuId: number;
  /** 款式被删掉时没有 */
  skuName?: string;
  acceptedAt: string;
}

/** 「我的登记」列表的一页。没有总数，只有还有没有下一页。 */
export interface MyRegistrationPage {
  items: MyRegistrationItem[];
  page: number;
  size: number;
  hasMore: boolean;
}

export interface SkinInfo {
  skin: string;
}

export interface Store {
  id: number;
  name: string;
  /** 经度 */
  x: number;
  /** 纬度 */
  y: number;
  address: string;
  /** "10:00:00" */
  openTime: string;
  closeTime: string;
  enabled: boolean;
}

export interface StoreForm {
  name: string;
  x: number;
  y: number;
  address: string;
  openTime: string;
  closeTime: string;
}

export interface DropForm {
  title: string;
  opensAt: string;
  closesAt: string;
  drawAt: string;
  paymentWindowMinutes: number;
  skus: { name: string; totalQuota: number; priceCents?: number }[];
}

export interface PageResult<T> {
  items: T[];
  total: number;
  page: number;
  size: number;
}

export type AckMode = 'BROKER_CONFIRM' | 'REDIS_STREAM' | 'SYNC_DB';

/** 查询失败时 error 有值，数字是 -1。 */
export interface QueueDepth {
  name: string;
  ready: number;
  unacked: number;
  consumers: number;
  error?: string;
}

export interface StreamBacklog {
  key: string;
  group: string;
  length: number;
  pending: number;
  undelivered: number;
  deadLetterLength: number;
  error?: string;
}

export interface DrawReadiness {
  dropId: number;
  ackMode: AckMode;
  redisTime: string;
  closesAt: string;
  deadlinePassed: boolean;
  settleAfterCloseMillis: number;
  settled: boolean;
  mainQueue: QueueDepth;
  deadLetterQueue: QueueDepth;
  stream: StreamBacklog;
  dbRegistrations: number;
  redisBitcount: number;
  bitcountNote: string;
  ready: boolean;
  reasons: string[];
}

export interface FieldError {
  field: string;
  message: string;
}
