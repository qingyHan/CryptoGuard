/** Why creating an account failed, in the terms the sign-up form explains to the user. */
export type RegisterFailureKind = 'rejected' | 'unreachable' | 'throttled' | 'unavailable' | 'malformed' | 'other'

export class RegisterFailure extends Error {
  readonly kind: RegisterFailureKind
  /** The backend's trace id, quoted to support when the failure is on their side. */
  readonly traceId: string | undefined

  constructor(kind: RegisterFailureKind, message: string, traceId?: string) {
    super(message)
    this.name = 'RegisterFailure'
    this.kind = kind
    this.traceId = traceId
  }
}

const withTrace = (text: string, traceId: string | undefined): string =>
  traceId === undefined ? text : `${text}（追踪号 ${traceId}）`

const MESSAGES: Readonly<Record<RegisterFailureKind, (failure: RegisterFailure) => string>> = {
  // The backend explains a refused registration itself: a taken username, or which field is invalid.
  rejected: (failure) => (failure.message === '' ? '注册信息不符合要求，请检查后重试' : failure.message),
  unreachable: () => '无法连接服务器，请检查网络后重试',
  throttled: () => '尝试次数过多，请稍后再试',
  unavailable: (failure) => withTrace('服务暂时不可用，请稍后再试', failure.traceId),
  malformed: (failure) => withTrace('服务返回的数据格式异常，请联系管理员', failure.traceId),
  other: (failure) => withTrace('注册失败，请稍后再试', failure.traceId),
}

/** What the sign-up form says about a failure: what happened and what to do next. */
export function registerFailureMessage(failure: RegisterFailure): string {
  return MESSAGES[failure.kind](failure)
}
