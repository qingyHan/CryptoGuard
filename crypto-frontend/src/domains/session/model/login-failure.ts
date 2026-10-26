/** Why signing in failed, in the terms the sign-in page explains to the user. */
export type LoginFailureKind =
  'rejected' | 'unreachable' | 'throttled' | 'unavailable' | 'malformed' | 'session-changed' | 'other'

export class LoginFailure extends Error {
  readonly kind: LoginFailureKind
  /** The backend's trace id, quoted to support when the failure is on their side. */
  readonly traceId: string | undefined

  constructor(kind: LoginFailureKind, message: string, traceId?: string) {
    super(message)
    this.name = 'LoginFailure'
    this.kind = kind
    this.traceId = traceId
  }
}

const withTrace = (text: string, traceId: string | undefined): string =>
  traceId === undefined ? text : `${text}（追踪号 ${traceId}）`

const MESSAGES: Readonly<Record<LoginFailureKind, (failure: LoginFailure) => string>> = {
  rejected: () => '用户名或密码不正确',
  unreachable: () => '无法连接服务器，请检查网络后重试',
  throttled: () => '尝试次数过多，请稍后再试',
  unavailable: (failure) => withTrace('服务暂时不可用，请稍后再试', failure.traceId),
  malformed: (failure) => withTrace('服务返回的数据格式异常，请联系管理员', failure.traceId),
  'session-changed': () => '其他标签页刚刚变更了登录状态，请重新提交',
  other: (failure) => (failure.message === '' ? withTrace('登录失败，请稍后再试', failure.traceId) : failure.message),
}

/** What the sign-in form says about a failure: what happened and what to do next. */
export function loginFailureMessage(failure: LoginFailure): string {
  return MESSAGES[failure.kind](failure)
}
