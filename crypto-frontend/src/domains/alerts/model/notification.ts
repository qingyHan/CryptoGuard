/**
 * Where alert notifications go (backend AlertNotificationRoutingService): the in-app channel and the
 * external ones, what was delivered, what failed and waits for a retry, the quiet hours, the symbols
 * that alert too often, and the reader's own routing rules.
 */
import type { AlertSeverity } from './alert'

export type DeliveryStatus = 'delivered' | 'pending' | 'failed' | 'dead-letter' | 'skipped' | 'read' | 'unknown'

export const DELIVERY_TEXT: Readonly<Record<DeliveryStatus, string>> = {
  delivered: '已投递',
  pending: '等待发送',
  failed: '失败',
  'dead-letter': '已放弃（重试次数用尽）',
  skipped: '跳过',
  read: '已读',
  unknown: '状态未知',
}

/** The channels as the backend names them, in words. */
const CHANNEL_TEXT: Readonly<Record<string, string>> = {
  IN_APP_WEBSOCKET: '站内通知',
  WEBHOOK: 'Webhook',
  EMAIL: '邮件',
  TELEGRAM: 'Telegram',
}

export const channelText = (channel: string): string => CHANNEL_TEXT[channel] ?? channel

/** A channel's readiness as the backend reports it, in words. */
const CHANNEL_STATE_TEXT: Readonly<Record<string, string>> = {
  READY: '就绪',
  PENDING_CONFIGURATION: '待配置',
  DISABLED: '已停用',
}

export const channelStateText = (state: string): string => CHANNEL_STATE_TEXT[state] ?? state

/** The external channels a rule may send to (the in-app channel follows every alert anyway). */
export const RULE_CHANNELS = ['WEBHOOK', 'EMAIL', 'TELEGRAM'] as const
export type RuleChannel = (typeof RULE_CHANNELS)[number]

export interface Delivery {
  id: number
  symbol: string | undefined
  severity: AlertSeverity | undefined
  status: DeliveryStatus
  channel: string
  /** Why it was routed or skipped, as the backend says (`NO_SUBSCRIBERS`, `RULE_MATCHED`, …). */
  reason: string | undefined
  createdAt: number | undefined
}

interface ChannelState {
  channel: string
  enabled: boolean
  status: string
}

export interface NotificationSummary {
  delivered: number
  failed: number
  skipped: number
  pending: number
  unread: number
  total: number
  /** Failed deliveries a retry would pick up. */
  retryBacklog: number
  /** Deliveries given up after the last allowed attempt; unknown when the backend does not say. */
  deadLettered: number | undefined
}

export interface NotificationOverview {
  summary: NotificationSummary
  subscriptions: string[]
  channels: ChannelState[]
  ruleCount: number
  enabledRuleCount: number
  quietHours: { enabled: boolean; active: boolean; startHourUtc: number; endHourUtc: number } | undefined
  fatiguedSymbols: string[]
  deliveries: Delivery[]
}

export interface NotificationRule {
  /** Absent for a rule not saved yet. */
  id: number | undefined
  name: string
  /** `*`, or a pair such as `BTC-USDT`. */
  symbolPattern: string
  severityMin: AlertSeverity
  channel: RuleChannel
  enabled: boolean
  /** Whether the rule is silent during the quiet hours. */
  quietHoursMuted: boolean
  /** 1–1000; the backend clamps anything else. */
  maxPerHour: number
}

/** What the backend fills in for a rule left at its defaults. */
export const RULE_DEFAULTS: Omit<NotificationRule, 'id' | 'name'> = {
  symbolPattern: '*',
  severityMin: 'high',
  channel: 'WEBHOOK',
  enabled: true,
  quietHoursMuted: true,
  maxPerHour: 60,
}

/**
 * How the routing panel stands: no access drops everything it had; a failure before any success is an
 * error, after one it keeps the earlier reading as a snapshot.
 */
export type RoutingState = 'denied' | 'loading' | 'error' | 'degraded' | 'ready'

export function routingStateOf(read: {
  denied: boolean
  failed: boolean
  hasData: boolean
  loading: boolean
}): RoutingState {
  if (read.denied) return 'denied'
  if (read.failed) return read.hasData ? 'degraded' : 'error'
  if (!read.hasData) return 'loading'
  return 'ready'
}

/** The panel's one-line health, from what it read. */
export function routingHealthText(state: RoutingState, summary: NotificationSummary | undefined): string {
  if (state === 'denied') return '无权访问'
  if (state === 'loading') return '读取中'
  if (state === 'error') return '暂不可用'
  if (state === 'degraded') return '历史快照'
  if (summary === undefined) return '暂不可用'
  if (summary.failed > 0) return '有失败投递'
  if (summary.deadLettered !== undefined && summary.deadLettered > 0) return '有放弃的投递'
  if (summary.pending > 0) return '等待发送'
  if (summary.delivered > 0) return '投递正常'
  return '暂无投递'
}
