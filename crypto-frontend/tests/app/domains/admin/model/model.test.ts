import { describe, expect, it } from 'vitest'

import {
  AI_STATE_TEXT,
  AdminReadFailure,
  CONSOLE_STATUS_LABEL,
  CONSOLE_STATUS_TONE,
  adminReadFailureMessage,
  aiStateOf,
  consoleScopeText,
  type AiConfiguration,
  type ConsoleEntry,
} from '@/domains/admin'

const providers: AiConfiguration['providers'] = [
  { slot: 'primary', hasEndpoint: true, hasModel: true, hasKey: true, configured: true },
  { slot: 'secondary', hasEndpoint: false, hasModel: false, hasKey: false, configured: false },
]
const configuration = (forcedOff: boolean, canAttemptLlm: boolean): AiConfiguration => ({
  forcedOff,
  canAttemptLlm,
  timeoutSeconds: 30,
  maxRetries: 2,
  providers,
})

describe('aiStateOf', () => {
  it('puts a forced switch-off first, then whether a complete provider exists', () => {
    expect(AI_STATE_TEXT[aiStateOf(configuration(true, false))]).toBe('环境强制禁用模型调用')
    expect(AI_STATE_TEXT[aiStateOf(configuration(false, true))]).toBe('配置齐备，尚未验证连接')
    expect(AI_STATE_TEXT[aiStateOf(configuration(false, false))]).toBe('模型配置不完整')
  })
})

describe('adminReadFailureMessage', () => {
  it.each([
    ['ai', 'forbidden', '无权读取模型配置，请重新确认账户权限。'],
    ['ai', 'unavailable', '配置状态暂不可用，请稍后刷新；当前无法判断模型配置。'],
    ['consoles', 'forbidden', '无权读取系统目录，请确认账户权限。'],
    ['consoles', 'unavailable', '系统目录暂不可用，请稍后刷新。'],
  ] as const)('explains a %s read that is %s', (subject, kind, text) => {
    const failure = new AdminReadFailure(kind)
    expect(failure).toBeInstanceOf(Error)
    expect(failure.name).toBe('AdminReadFailure')
    expect(adminReadFailureMessage(subject, failure)).toBe(text)
  })
})

/** Flink's entry, probed or not. */
const entry = (probed: boolean): ConsoleEntry => ({
  id: 'flink',
  name: 'Flink Web UI',
  status: 'RUNNING',
  probed,
  checkedAt: probed ? 1 : undefined,
  link: { state: 'not-configured' },
})

describe('consoles', () => {
  it('says what a status covers', () => {
    expect(consoleScopeText(entry(true))).toBe('必需 Flink 作业检查')
    expect(consoleScopeText(entry(false))).toBe('未接入健康探针')
  })

  it('labels every status and gives it a tone', () => {
    expect(CONSOLE_STATUS_LABEL).toEqual({
      RUNNING: '必需作业运行中',
      STARTING: '启动中',
      FAILED: '作业失败',
      STOPPED: '已停止',
      DEGRADED: '部分降级',
      DISCONNECTED: '连接失败',
      ERROR: '检查失败',
      UNKNOWN: '未确认',
    })
    expect(CONSOLE_STATUS_TONE.RUNNING).toBe('ok')
    expect(CONSOLE_STATUS_TONE.DEGRADED).toBe('warning')
    expect(CONSOLE_STATUS_TONE.FAILED).toBe('critical')
    expect(CONSOLE_STATUS_TONE.UNKNOWN).toBe('neutral')
  })
})
