import { ProhibitIcon } from '@phosphor-icons/react/dist/csr/Prohibit'
import { QuestionIcon } from '@phosphor-icons/react/dist/csr/Question'
import { ShieldCheckIcon } from '@phosphor-icons/react/dist/csr/ShieldCheck'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'

import {
  ACTION_TEXT,
  DECISION_TEXT,
  GATE_TEXT,
  reasonText,
  RISK_LEVEL_TEXT,
  SIDE_TEXT,
  type GateStatus,
  type RiskDecision,
} from '@/domains/analysis'
import { KeyValueList, Tag } from '@/shared/ui'

import { DirectionMark } from './ConfluencePanel'
import { numberText, percentText, priceText, UNKNOWN, usdText } from './format'

const GATE_LOOK: Readonly<Record<GateStatus, { box: string; text: string; icon: typeof ShieldCheckIcon }>> = {
  PASS: { box: 'border-consensus-fg/40 bg-consensus/8', text: 'text-consensus-fg', icon: ShieldCheckIcon },
  WARN: { box: 'border-warning-fg/40 bg-warning/8', text: 'text-warning-fg', icon: WarningIcon },
  BLOCK: { box: 'border-critical-fg/40 bg-critical/8', text: 'text-critical-fg', icon: ProhibitIcon },
  UNKNOWN: { box: 'border-info-fg/40 bg-info/8', text: 'text-info-fg', icon: QuestionIcon },
}

const DECISION_TONE: Readonly<Record<string, 'ok' | 'warning' | 'critical'>> = {
  READY: 'ok',
  WATCH_ONLY: 'warning',
  BLOCKED: 'critical',
}

const LEVEL_TONE: Readonly<Record<string, 'ok' | 'warning' | 'high' | 'critical'>> = {
  LOW: 'ok',
  MEDIUM: 'warning',
  HIGH: 'high',
  CRITICAL: 'critical',
}

const named = (table: Readonly<Record<string, string>>, value: string | undefined): string =>
  value === undefined ? UNKNOWN : (table[value] ?? value)

/** The pre-trade gate: the first thing a trader must see, in its own colour and words. */
function Gate({ gate }: { gate: RiskDecision['gate'] }): React.JSX.Element {
  if (gate.status === undefined) {
    return (
      <div className="rounded-control border border-rule bg-ink-2 px-4 py-3 text-sm text-text-2">
        预交易门禁：后端没有报告门禁状态，不能视为通过。
      </div>
    )
  }
  const look = GATE_LOOK[gate.status]
  const Icon = look.icon
  return (
    <section aria-label="预交易门禁" className={`flex flex-col gap-2 rounded-control border px-4 py-3 ${look.box}`}>
      <p className={`flex items-center gap-2 font-semibold ${look.text}`}>
        <Icon size={18} weight="fill" aria-hidden="true" />
        预交易门禁 {GATE_TEXT[gate.status]}
        {(gate.status === 'UNKNOWN' || gate.allowed === false) && (
          <span className="text-xs font-normal">（不允许下单）</span>
        )}
      </p>
      {gate.primaryReason !== undefined && (
        <p className="text-sm text-text-1">主因：{reasonText(gate.primaryReason)}</p>
      )}
      {gate.reasons.length > 0 && (
        <ul className="flex flex-wrap gap-1.5">
          {gate.reasons.map((reason) => (
            <li key={reason}>
              <Tag tone={gate.status === 'PASS' ? 'neutral' : 'warning'}>{reasonText(reason)}</Tag>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

/** Stop, entry and target on one line, in price order. */
function PriceLadder({ intent }: { intent: RiskDecision['intent'] }): React.JSX.Element {
  const rungs = [
    { label: '止损', value: intent.stopLoss },
    { label: '入场', value: intent.entry },
    { label: '止盈', value: intent.takeProfit },
  ]
  return (
    <ol aria-label="订单意图价格梯" className="grid grid-cols-3 gap-2 text-center">
      {rungs.map((rung) => (
        <li key={rung.label} className="flex flex-col rounded-control bg-ink-2 px-2 py-2">
          <span className="text-xs text-text-3">{rung.label}</span>
          <span className="text-sm font-medium text-text-1 tabular">
            {rung.value === undefined || rung.value <= 0 ? '—' : priceText(rung.value)}
          </span>
        </li>
      ))}
    </ol>
  )
}

/** The real-time risk decision, read whole: decision, gate, order intent, risk profile, portfolio risk. */
export function RiskDecisionView({ risk }: { risk: RiskDecision }): React.JSX.Element {
  const confidence = risk.confidence
  const intent = risk.gate.status === 'UNKNOWN' ? undefined : risk.intent
  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center gap-2">
        <Tag tone={risk.status === undefined ? 'neutral' : (DECISION_TONE[risk.status] ?? 'neutral')}>
          {named(DECISION_TEXT, risk.status)}
        </Tag>
        <Tag tone={risk.level === undefined ? 'neutral' : (LEVEL_TONE[risk.level] ?? 'neutral')}>
          {named(RISK_LEVEL_TEXT, risk.level)}
        </Tag>
        <span className="text-sm text-text-2">
          意图 {named(ACTION_TEXT, risk.action)} · 行情方向{' '}
          {risk.marketDirection === undefined ? (
            named(SIDE_TEXT, risk.side)
          ) : (
            <DirectionMark direction={risk.marketDirection} />
          )}{' '}
          · 置信度 {confidence === undefined ? UNKNOWN : `${numberText(confidence, 1)} / 100`}
        </span>
      </div>
      <Gate gate={risk.gate} />
      {risk.reasons.length > 0 && (
        <div className="flex flex-col gap-1.5">
          <p className="text-xs text-text-3">决策原因</p>
          <ul className="flex flex-wrap gap-1.5">
            {risk.reasons.map((reason) => (
              <li key={reason}>
                <Tag tone="warning">{reasonText(reason)}</Tag>
              </li>
            ))}
          </ul>
        </div>
      )}
      {intent !== undefined && <PriceLadder intent={intent} />}
      <div className="grid gap-x-8 gap-y-4 md:grid-cols-2">
        <KeyValueList
          items={[
            { key: '建议名义本金', value: usdText(intent?.notional) },
            {
              key: '数量',
              value: intent?.size === undefined ? UNKNOWN : intent.size <= 0 ? '—' : numberText(intent.size, 6),
            },
            { key: '最大亏损', value: usdText(intent?.maxLoss) },
            { key: '风险预算', value: percentText(risk.profile.riskPct) },
            { key: '账户权益', value: usdText(risk.profile.accountEquity) },
            {
              key: '止损距离',
              value:
                risk.profile.stopDistanceBps === undefined
                  ? UNKNOWN
                  : `${numberText(risk.profile.stopDistanceBps, 0)} bps`,
            },
            {
              key: '盈亏比',
              value:
                risk.profile.rewardRisk === undefined || risk.profile.rewardRisk <= 0
                  ? '—'
                  : `1 : ${numberText(risk.profile.rewardRisk, 1)}`,
            },
            { key: '名义本金上限', value: usdText(risk.profile.maxNotional) },
          ]}
        />
        <KeyValueList
          items={[
            {
              key: '组合敞口',
              value: `${percentText(risk.portfolio.projectedExposurePct)}（预警 ${percentText(risk.portfolio.warnPct, 0)} · 上限 ${percentText(risk.portfolio.limitPct, 0)}）`,
            },
            { key: 'VaR 95', value: usdText(risk.portfolio.valueAtRisk95) },
            { key: 'ES 95', value: usdText(risk.portfolio.expectedShortfall95) },
            { key: '相关性压力系数', value: numberText(risk.portfolio.correlationMultiplier) },
            { key: '配置版本', value: risk.config.version ?? UNKNOWN },
            { key: '配置来源', value: risk.config.source ?? UNKNOWN },
            {
              key: '账户适配器',
              value: `${risk.config.provider ?? UNKNOWN} · ${
                risk.account.connected === true
                  ? '已接入'
                  : risk.account.connected === false
                    ? '持仓不可用'
                    : '接入状态未知'
              }`,
            },
          ]}
        />
      </div>
      {risk.account.connected === false && (
        <p className="text-xs text-text-3">
          账户持仓不可用。{risk.account.reason === undefined ? '后端未说明原因' : reasonText(risk.account.reason)}。
        </p>
      )}
    </div>
  )
}
