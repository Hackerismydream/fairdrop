import { ApiError, retryLaterSeconds, type ApiResult } from '../api/client';
import type { MyRegistration, RegisterResponse } from '../api/types';

/**
 * 登记接口的每一种回答对应一段给用户看的话。按响应里的 code / status 分，不猜提示文字。
 * 后端的回法见 docs/design.md 的「一次登记怎么走」「202 是什么意思」和 RegistrationController 的注释。
 */
export type RegisterOutcomeKind =
  | 'REGISTERED'
  | 'ALREADY_REGISTERED'
  | 'PROCESSING'
  | 'PROCESSING_VERIFYING'
  | 'SKU_LOCKED'
  | 'REAL_NAME_REQUIRED'
  | 'NOT_ELIGIBLE'
  | 'NOT_OPEN'
  | 'CLOSED'
  | 'DROP_NOT_FOUND'
  | 'SKU_INVALID'
  | 'UNAUTHENTICATED'
  | 'BUSY'
  | 'UNKNOWN';

export type Tone = 'success' | 'info' | 'warning' | 'error';

export interface RegisterOutcome {
  kind: RegisterOutcomeKind;
  tone: Tone;
  title: string;
  description: string;
  /** 后端的原话（message 或 detail），放在说明下面，方便和接口对照 */
  serverMessage?: string;
  httpStatus: number;
  code?: string;
  skuId?: number;
  /** 409 换款式时后端点名的款式（他登记的那个）；核对模式下库里还没有行时没有 */
  skuName?: string;
  acceptedAt?: string;
  /** 拿到这个结果后要不要自动查「我的登记」直到出结果 */
  poll: boolean;
  /** 要不要再查一次「我的登记」，把款式显示出来（换款式被拒时） */
  lookupMine: boolean;
  action?: 'REAL_NAME' | 'LOGIN';
  /** 503 之后自动重试的那一次拿到的结果（第 4.3 节）：处理中的要更早提示按原来的款式再交一次 */
  afterBusyRetry?: boolean;
  /** BUSY：服务端给的 Retry-After 秒数（已经按上限截过） */
  retryAfterSeconds?: number;
}

/** 没传外壳文案时用的叫法，和默认的潮玩外壳一样。 */
const DEFAULT_SKU_NOUN = '款式';

export interface OutcomeContext {
  /** 这次结果是不是「503 之后自动重试」拿到的 */
  afterBusyRetry?: boolean;
  /** 当前外壳怎么称呼 SKU（skin.copy.skuNoun），比如「款式」「鞋码」 */
  skuNoun?: string;
}

/** 200 / 202。 */
export function outcomeFromResponse(
  result: ApiResult<RegisterResponse>,
  { afterBusyRetry = false, skuNoun = DEFAULT_SKU_NOUN }: OutcomeContext = {},
): RegisterOutcome {
  const body = result.data;
  // code 用响应里的 status 原样显示（REGISTERED / ALREADY_REGISTERED / PROCESSING），不用前端自己起的名字
  const base = {
    httpStatus: result.status,
    code: body.status,
    serverMessage: body.message,
    skuId: body.skuId,
    acceptedAt: body.acceptedAt,
    afterBusyRetry,
  };
  if (result.status === 202 || body.status === 'PROCESSING') {
    if (body.skuId === undefined) {
      // 核对模式：Redis 切过主或重启过，系统在按数据库核对名单，这段时间不按 Redis 说成功
      return {
        ...base,
        kind: 'PROCESSING_VERIFYING',
        tone: 'info',
        title: '已受理，系统正在核对',
        description:
          `后台的 Redis 刚切换过，系统正在按数据库核对登记名单，这段时间提交的登记都先显示「处理中」，不代表失败。最终${skuNoun}以「我的登记」为准，页面会自动查询。`,
        poll: true,
        lookupMine: false,
      };
    }
    return {
      ...base,
      kind: 'PROCESSING',
      tone: 'info',
      title: '已受理，正在写入名单',
      description:
        '服务端收到了这次登记，但还没确认写进名单：可能还在排队，也可能这次没送达。这不是失败，页面会自动查询「我的登记」，写进名单后这里会更新。',
      poll: true,
      lookupMine: false,
    };
  }
  if (body.status === 'ALREADY_REGISTERED') {
    return {
      ...base,
      kind: 'ALREADY_REGISTERED',
      tone: 'success',
      title: '你已经登记过这场发售',
      description: `名单里已经有你的登记，重复提交不会多占名额。${skuNoun}和受理时间以名单里的为准。`,
      poll: false,
      lookupMine: false,
    };
  }
  return {
    ...base,
    kind: 'REGISTERED',
    tone: 'success',
    title: '登记成功',
    description: '登记消息已经可靠送达，稍后写进名单。名单以「我的登记」为准。',
    poll: false,
    lookupMine: false,
  };
}

/** 4xx / 5xx / 连不上。 */
export function outcomeFromError(error: unknown, { afterBusyRetry = false, skuNoun = DEFAULT_SKU_NOUN }: OutcomeContext = {}): RegisterOutcome {
  if (!(error instanceof ApiError)) {
    return unknown(0, undefined, error instanceof Error ? error.message : undefined, skuNoun);
  }
  if (retryLaterSeconds(error) !== undefined) {
    return busyOutcome(error, { retrying: false });
  }
  const base = { httpStatus: error.status, code: error.code, serverMessage: error.message, afterBusyRetry };
  switch (error.code) {
    case 'REGISTRATION_SKU_LOCKED':
      // 409 带着他登记的款式（skuId、skuName），直接显示；核对模式下库里还没有行时不带，再查「我的登记」
      return {
        ...base,
        kind: 'SKU_LOCKED',
        tone: 'warning',
        title: `登记后不能更换${skuNoun}`,
        description: `这场发售以你第一次提交的${skuNoun}为准，这次换的${skuNoun}没有提交。`,
        skuId: error.skuId,
        skuName: error.skuName,
        poll: false,
        lookupMine: error.skuId === undefined,
      };
    case 'REAL_NAME_REQUIRED':
      return {
        ...base,
        kind: 'REAL_NAME_REQUIRED',
        tone: 'warning',
        title: '需要先完成实名',
        description: '这场发售按实名登记。完成实名后回到这里再提交，这次提交没有占用你的登记机会。',
        poll: false,
        lookupMine: false,
        action: 'REAL_NAME',
      };
    case 'REGISTRATION_NOT_OPEN':
      return {
        ...base,
        kind: 'NOT_OPEN',
        tone: 'warning',
        title: '登记还没开始',
        description: '按服务端时间，这场发售还没到开放登记的时刻。开放后再提交。',
        poll: false,
        lookupMine: false,
      };
    case 'REGISTRATION_CLOSED':
      if (afterBusyRetry) {
        // 503 那次的脚本可能已经执行了（有去重位、有首次受理），但消息没发出去，重试时已经过了截止（第 4.3 节）
        return {
          ...base,
          kind: 'CLOSED',
          tone: 'warning',
          title: '刚才那次没有确认成功，登记已截止',
          description: '',
          poll: false,
          lookupMine: false,
        };
      }
      return {
        ...base,
        kind: 'CLOSED',
        tone: 'warning',
        title: '登记已截止',
        description: '按服务端时间已经过了截止时刻，不再受理新的登记，也不能补交。',
        poll: false,
        lookupMine: false,
      };
    case 'DROP_NOT_FOUND':
      return {
        ...base,
        kind: 'DROP_NOT_FOUND',
        tone: 'error',
        title: '这场发售不存在或已取消',
        description: '可能刚被取消。回到发售列表看看别的。',
        poll: false,
        lookupMine: false,
      };
    case 'SKU_NOT_IN_DROP':
    case 'INVALID_REQUEST':
    case 'INVALID_REQUEST_BODY':
      return {
        ...base,
        kind: 'SKU_INVALID',
        tone: 'error',
        title: `${skuNoun}不对`,
        description: `选的${skuNoun}不属于这场发售。刷新页面后重新选一个${skuNoun}。`,
        poll: false,
        lookupMine: false,
      };
    case 'UNAUTHENTICATED':
      return {
        ...base,
        kind: 'UNAUTHENTICATED',
        tone: 'warning',
        title: '请先登录',
        description: '登录已失效，重新登录后再提交。',
        poll: false,
        lookupMine: false,
        action: 'LOGIN',
      };
    default:
      if (error.status === 403) {
        // 别的外壳的资格规则，code 由外壳决定
        return {
          ...base,
          kind: 'NOT_ELIGIBLE',
          tone: 'warning',
          title: '暂时不能登记',
          description: '不满足这场发售的登记条件，原因见下方服务端的说明。',
          poll: false,
          lookupMine: false,
        };
      }
      return unknown(error.status, error.code, error.message, skuNoun);
  }
}

/**
 * 503 带 Retry-After：服务繁忙，这次可能没生效，也可能生效了一部分；登记重试是安全的（去重位 + 首次受理记录）。
 * retrying：正在按 Retry-After 倒计时，到点自动再交一次；false 是自动重试以后还是 503，让用户自己再点。
 */
export function busyOutcome(error: ApiError, { retrying }: { retrying: boolean }): RegisterOutcome {
  return {
    kind: 'BUSY',
    tone: 'warning',
    title: retrying ? '人太多，正在重试' : '服务繁忙，稍后再试',
    description: '',
    serverMessage: error.message,
    httpStatus: error.status,
    code: error.code,
    retryAfterSeconds: retryLaterSeconds(error),
    poll: false,
    lookupMine: false,
  };
}

function unknown(status: number, code: string | undefined, message: string | undefined, skuNoun: string): RegisterOutcome {
  return {
    kind: 'UNKNOWN',
    tone: 'error',
    title: '这次没有拿到结果',
    description:
      `请求没有正常返回，不能说明登记成功还是失败。请到「我的登记」查看；名单里没有的话，按原来的${skuNoun}再提交一次。`,
    serverMessage: message,
    httpStatus: status,
    code,
    poll: false,
    lookupMine: false,
  };
}

/** 「我的登记」的状态，对应一段给用户看的话。核对模式下 PROCESSING、NOT_REGISTERED 换一种说法。 */
export interface MineView {
  tone: Tone | 'default';
  label: string;
  description: string;
  verifying: boolean;
}

export function describeMine(mine: MyRegistration, skuNoun = DEFAULT_SKU_NOUN): MineView {
  // 旧版后端没有 verifying 字段：PROCESSING 不带款式就是核对模式（docs/design.md 的「202 是什么意思」）
  const verifying = mine.verifying ?? (mine.status === 'PROCESSING' && mine.skuId === undefined);
  switch (mine.status) {
    case 'REGISTERED':
    case 'ALREADY_REGISTERED':
      return { tone: 'success', label: '已登记', description: '已经写进登记名单。', verifying: false };
    case 'PROCESSING':
      return verifying
        ? {
            tone: 'info',
            label: '处理中 · 核对中',
            description:
              `已受理。后台的 Redis 刚切换过，系统正在按数据库核对名单，核对期间不显示${skuNoun}，最终${skuNoun}以写进名单的为准。稍后再查。`,
            verifying: true,
          }
        : {
            tone: 'info',
            label: '处理中',
            description:
              `已受理，正在写进名单。截止前一直没变成「已登记」的话，请按原来的${skuNoun}重新提交一次。`,
            verifying: false,
          };
    case 'NOT_REGISTERED':
      return verifying
        ? {
            tone: 'warning',
            label: '名单里暂时没有',
            description:
              '系统正在核对名单。如果你刚提交过，记录可能还在路上，请稍后再查；没提交过的话，可以直接登记。',
            verifying: true,
          }
        : { tone: 'default', label: '未登记', description: '你还没有登记这场发售。', verifying: false };
  }
}

/**
 * 「我的登记」状态标签的颜色。Ant Design Tag 的状态色只有 success / processing / warning / error / default，
 * 没有 info：传 info 会被当成自定义颜色名，渲染成灰的。处理中用 processing（主题的 colorInfo）。
 */
export function tagColorOf(tone: MineView['tone']): 'success' | 'processing' | 'warning' | 'error' | 'default' {
  return tone === 'info' ? 'processing' : tone;
}

/** 202 后等待名单确认时的查询间隔，先每秒一次，10 秒后每 2 秒，30 秒后每 5 秒。 */
export function pollDelay(elapsedMs: number): number {
  if (elapsedMs < 10_000) return 1000;
  if (elapsedMs < 30_000) return 2000;
  return 5000;
}
