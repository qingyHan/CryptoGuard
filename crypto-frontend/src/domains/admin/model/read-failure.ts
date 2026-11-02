/** Why an administrative read failed: the account may not read it, or it cannot be read now. */
export type AdminReadFailureKind = 'forbidden' | 'unavailable'

export class AdminReadFailure extends Error {
  readonly kind: AdminReadFailureKind

  constructor(kind: AdminReadFailureKind) {
    super(kind)
    this.name = 'AdminReadFailure'
    this.kind = kind
  }
}

const MESSAGES = {
  ai: {
    forbidden: '无权读取模型配置，请重新确认账户权限。',
    unavailable: '配置状态暂不可用，请稍后刷新；当前无法判断模型配置。',
  },
  consoles: {
    forbidden: '无权读取系统目录，请确认账户权限。',
    unavailable: '系统目录暂不可用，请稍后刷新。',
  },
} as const

/** What a panel says when its read failed. A failure never reads as "not configured". */
export function adminReadFailureMessage(subject: keyof typeof MESSAGES, failure: AdminReadFailure): string {
  return MESSAGES[subject][failure.kind]
}
