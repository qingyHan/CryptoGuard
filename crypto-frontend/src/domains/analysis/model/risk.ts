/**
 * The real-time risk decision of one pair (`GET /analysis/risk/decision`, RealtimeRiskDecisionEngine),
 * read whole: the decision, the order it would place, the risk profile, the portfolio risk and the
 * pre-trade gate, its configuration and whether account evidence is available. The gate is what a
 * trader must not miss: a gate the backend did not report is unknown, never "passed".
 * `riskPct` and every `*Pct` are percentages already.
 */
import { booleanIn, isRecord, momentIn, numberIn, recordAt, textIn, textsIn } from '@/shared/lib/fields'
import { directionOfText, type Direction } from './report'

export type GateStatus = 'PASS' | 'WARN' | 'BLOCK' | 'UNKNOWN'

const isGate = (value: string | undefined): value is GateStatus =>
  value === 'PASS' || value === 'WARN' || value === 'BLOCK' || value === 'UNKNOWN'

export const GATE_TEXT: Readonly<Record<GateStatus, string>> = {
  PASS: '通过',
  WARN: '警告',
  BLOCK: '阻断',
  UNKNOWN: '未知',
}

export const DECISION_TEXT: Readonly<Record<string, string>> = {
  READY: '可执行',
  WATCH_ONLY: '仅观察',
  BLOCKED: '阻断',
}

export const RISK_LEVEL_TEXT: Readonly<Record<string, string>> = {
  LOW: '低风险',
  MEDIUM: '中风险',
  HIGH: '高风险',
  CRITICAL: '高危',
}

export const ACTION_TEXT: Readonly<Record<string, string>> = {
  OPEN_LONG: '开多',
  OPEN_SHORT: '开空',
  NO_TRADE: '不交易',
}

export const SIDE_TEXT: Readonly<Record<string, string>> = { LONG: '多', SHORT: '空', FLAT: '无方向' }

export interface RiskDecision {
  status: string | undefined
  level: string | undefined
  action: string | undefined
  side: string | undefined
  signal: string | undefined
  marketDirection: Direction | undefined
  /** 0–100. */
  confidence: number | undefined
  reasons: readonly string[]
  intent: {
    entry: number | undefined
    stopLoss: number | undefined
    takeProfit: number | undefined
    size: number | undefined
    notional: number | undefined
    maxLoss: number | undefined
    rewardRisk: number | undefined
    cappedByMaxNotional: boolean | undefined
  }
  profile: {
    accountEquity: number | undefined
    /** Percent of equity at risk per trade. */
    riskPct: number | undefined
    riskAmount: number | undefined
    minConfidence: number | undefined
    maxNotional: number | undefined
    stopDistanceBps: number | undefined
    rewardRisk: number | undefined
  }
  portfolio: {
    currentExposurePct: number | undefined
    projectedExposurePct: number | undefined
    warnPct: number | undefined
    limitPct: number | undefined
    valueAtRisk95: number | undefined
    expectedShortfall95: number | undefined
    correlationMultiplier: number | undefined
  }
  gate: {
    status: GateStatus | undefined
    allowed: boolean | undefined
    primaryReason: string | undefined
    reasons: readonly string[]
    evaluatedAt: number | undefined
  }
  config: {
    version: string | undefined
    source: string | undefined
    provider: string | undefined
  }
  account: {
    connected: boolean | undefined
    provider: string | undefined
    /** Why the account position snapshot was unavailable, as the backend says. */
    reason: string | undefined
  }
  generatedAt: number | undefined
}

/** GET /analysis/risk/decision. */
export function riskDecisionFrom(data: unknown): RiskDecision {
  if (!isRecord(data)) throw new TypeError('The risk decision is not an object.')
  const source = recordAt(data, 'source')
  const intent = recordAt(data, 'orderIntent')
  const profile = recordAt(data, 'riskProfile')
  const portfolio = recordAt(data, 'portfolioRisk')
  const gate = recordAt(data, 'preTradeGate')
  const config = recordAt(data, 'riskConfig')
  const account = recordAt(data, 'accountSnapshot')
  const gateStatus = textIn(gate, 'status') ?? textIn(portfolio, 'gateStatus')
  return {
    status: textIn(data, 'decisionStatus'),
    level: textIn(data, 'riskLevel'),
    action: textIn(data, 'action'),
    side: textIn(data, 'side'),
    signal: textIn(data, 'signal'),
    marketDirection: directionOfText(textIn(source, 'dominantDirection')),
    confidence: numberIn(source, 'confidence') ?? numberIn(data, 'confidence'),
    reasons: textsIn(data, 'reasons'),
    intent: {
      entry: numberIn(intent, 'entryPrice'),
      stopLoss: numberIn(intent, 'stopLossPrice'),
      takeProfit: numberIn(intent, 'takeProfitPrice'),
      size: numberIn(intent, 'positionSize'),
      notional: numberIn(intent, 'positionNotional'),
      maxLoss: numberIn(intent, 'maxLossAmount'),
      rewardRisk: numberIn(intent, 'riskRewardRatio'),
      cappedByMaxNotional: booleanIn(intent, 'cappedByMaxNotional'),
    },
    profile: {
      accountEquity: numberIn(profile, 'accountEquity'),
      riskPct: numberIn(profile, 'riskPct'),
      riskAmount: numberIn(profile, 'riskAmount'),
      minConfidence: numberIn(profile, 'minConfidence'),
      maxNotional: numberIn(profile, 'maxNotional'),
      stopDistanceBps: numberIn(profile, 'stopDistanceBps'),
      rewardRisk: numberIn(profile, 'rewardRiskRatio'),
    },
    portfolio: {
      currentExposurePct: numberIn(portfolio, 'currentExposurePct'),
      projectedExposurePct: numberIn(portfolio, 'projectedExposurePct'),
      warnPct: numberIn(portfolio, 'exposureWarnPct'),
      limitPct: numberIn(portfolio, 'exposureLimitPct'),
      valueAtRisk95: numberIn(portfolio, 'valueAtRisk95'),
      expectedShortfall95: numberIn(portfolio, 'expectedShortfall95'),
      correlationMultiplier: numberIn(portfolio, 'correlationMultiplier'),
    },
    gate: {
      status: isGate(gateStatus) ? gateStatus : undefined,
      allowed: booleanIn(gate, 'allowed'),
      // The backend writes NONE when nothing stands in the way: that is no reason to show.
      primaryReason: textIn(gate, 'primaryReason') === 'NONE' ? undefined : textIn(gate, 'primaryReason'),
      reasons: textsIn(gate, 'reasons').length > 0 ? textsIn(gate, 'reasons') : textsIn(portfolio, 'gateReasons'),
      evaluatedAt: momentIn(gate, 'evaluatedAt'),
    },
    config: {
      version: textIn(config, 'configVersion'),
      source: textIn(config, 'source'),
      provider: textIn(account, 'provider') ?? textIn(config, 'accountProvider'),
    },
    account: {
      connected: booleanIn(account, 'available'),
      provider: textIn(account, 'provider'),
      reason: textIn(recordAt(account, 'metadata'), 'reason'),
    },
    generatedAt: momentIn(data, 'generatedAt'),
  }
}

const REASON_TEXT: Readonly<Record<string, string>> = {
  INVALID_PRICE: '价格无效',
  NO_DIRECTIONAL_SIGNAL: '没有方向性信号',
  CONFLUENCE_NOT_ACTIONABLE: '多周期共振不可执行',
  CONFIDENCE_BELOW_MIN: '置信度低于下限',
  RISK_FLAG_BLOCKED: '风险标记阻断',
  PORTFOLIO_RISK_BLOCKED: '组合风险阻断',
  ACCOUNT_POSITION_UNKNOWN: '账户持仓未知',
  ORDER_BELOW_PRECISION: '建议订单低于精度下限',
  EXPOSURE_LIMIT_EXCEEDED: '敞口超过上限',
  EXPOSURE_WARN_THRESHOLD: '敞口超过预警线',
  VAR_EXCEEDS_RISK_BUDGET: 'VaR 超过风险预算',
  CORRELATION_STRESS_MULTIPLIER: '相关性压力系数生效',
  'external-account-adapter-not-configured': '未配置外部账户适配器',
  'invalid-snapshot': '账户快照无效',
}

/** A reason code in words, keeping its detail: `CONFLUENCE_NOT_ACTIONABLE=INSUFFICIENT_DATA`. */
export function reasonText(code: string): string {
  const [head = code, detail] = code.split('=')
  const word = REASON_TEXT[head]
  if (word === undefined) return code
  return detail === undefined ? word : `${word}（${detail}）`
}
