/**
 * 表单和摘要共用参数描述；数值范围与整数要求来自 API 拥有的同一构建期合同。
 * 可新建类型、旧别名的编辑方式及标签由界面负责，不把展示精度当成业务限制。
 */
import contract from '../../../../../crypto-api-service/src/main/resources/contracts/strategy-parameters.json' with { type: 'json' }

import { numberIn } from '@/shared/lib/fields'

export interface ParameterSpec {
  key: keyof typeof contract.parameters
  label: string
  /** Written after the value: 「%」「分钟」. */
  unit: string
  min: number
  max: number
  integer: boolean
  defaultValue: number
  description: string
}

/** A type is not a severity: the ones the engine runs read alike, the old ones it does not run are muted. */
type TypeTone = 'info' | 'neutral'

export interface StrategyType {
  type: string
  label: string
  tone: TypeTone
  /** Offered for a new strategy, and to switch a strategy to. */
  creatable: boolean
  /** Its parameters are edited here; otherwise they are kept as stored. */
  editable: boolean
  parameters: readonly ParameterSpec[]
}

const threshold = (label: string): ParameterSpec => ({
  key: 'threshold',
  ...contract.parameters.threshold,
  label,
  unit: '%',
  defaultValue: 5,
  description: '在时间窗口内的价格变动幅度达到该百分比时触发',
})

const current = { creatable: true, editable: true } as const

const timeWindow: ParameterSpec = {
  key: 'timeWindow',
  ...contract.parameters.timeWindow,
  label: '时间窗口',
  unit: '分钟',
  defaultValue: 60,
  description: '计算价格变动的回看时长',
}

const volume: readonly ParameterSpec[] = [
  {
    key: 'multiplier',
    ...contract.parameters.multiplier,
    label: '倍数',
    unit: '倍',
    defaultValue: 3,
    description: '当前成交量达到基准均值的该倍数时触发',
  },
  {
    key: 'baseWindow',
    ...contract.parameters.baseWindow,
    label: '基准窗口',
    unit: '小时',
    defaultValue: 24,
    description: '计算成交量基准均值的回看时长',
  },
]

const whale: readonly ParameterSpec[] = [
  {
    key: 'minAmount',
    ...contract.parameters.minAmount,
    label: '最小金额',
    unit: 'USDT',
    defaultValue: 100_000,
    description: '单笔成交额不低于该金额时触发',
  },
]

/** An older type the engine runs as its newer twin: edited like it, never offered anew. */
const twin = { creatable: false, editable: true } as const
/** An older type whose parameters are not known here; the backend says what it allows of it. */
const kept = { creatable: false, editable: false } as const

export const STRATEGY_TYPES: readonly StrategyType[] = [
  {
    type: 'PRICE_SPIKE',
    label: '价格暴涨',
    tone: 'info',
    ...current,
    parameters: [threshold('上涨阈值'), timeWindow],
  },
  {
    type: 'PRICE_DROP',
    label: '价格暴跌',
    tone: 'info',
    ...current,
    parameters: [threshold('下跌阈值'), timeWindow],
  },
  {
    type: 'VOLUME_ANOMALY',
    label: '交易量异常',
    tone: 'info',
    ...current,
    parameters: volume,
  },
  {
    type: 'WHALE_TRADE',
    label: '巨鲸交易',
    tone: 'info',
    ...current,
    parameters: whale,
  },
  { type: 'PRICE_ALERT', label: '价格预警（旧类型）', tone: 'neutral', ...kept, parameters: [] },
  {
    type: 'VOLUME_ALERT',
    label: '成交量预警（旧类型）',
    tone: 'neutral',
    ...twin,
    parameters: volume,
  },
  { type: 'WHALE_ALERT', label: '巨鲸预警（旧类型）', tone: 'neutral', ...twin, parameters: whale },
  { type: 'VOLATILITY_ALERT', label: '波动率预警（旧类型）', tone: 'neutral', ...kept, parameters: [] },
]

export const CREATABLE_TYPES = STRATEGY_TYPES.filter((each) => each.creatable)

/** The type of `name`; a type not registered here is shown by its name and kept as stored. */
export function typeOf(name: string): StrategyType {
  return (
    STRATEGY_TYPES.find((each) => each.type === name) ?? {
      type: name,
      label: name,
      tone: 'neutral',
      ...kept,
      parameters: [],
    }
  )
}

/** A type's default parameters: what a new strategy of it starts with. */
export const defaultsOf = (type: StrategyType): Readonly<Record<string, number>> =>
  Object.fromEntries(type.parameters.map((spec) => [spec.key, spec.defaultValue]))

const valueText = (value: number): string => value.toLocaleString('en-US', { maximumFractionDigits: 20 })

/**
 * The parameters in words, each with its unit: 「上涨阈值 5%」「时间窗口 60 分钟」. A missing or
 * non-numeric value is said to be missing, never read as 0; an unregistered type lists its parameters
 * as they are.
 */
export function parameterSummary(typeName: string, parameters: Readonly<Record<string, unknown>>): string[] {
  const type = typeOf(typeName)
  if (type.parameters.length === 0) {
    return Object.entries(parameters).map(([key, value]) => `${key} ${JSON.stringify(value)}`)
  }
  return type.parameters.map((spec) => {
    // The engine reads a number written as text the same way.
    const value = numberIn(parameters, spec.key)
    return value !== undefined
      ? `${spec.label} ${valueText(value)}${spec.unit === '%' ? '%' : ` ${spec.unit}`}`
      : `${spec.label} 未提供`
  })
}

/** What is wrong with a parameter typed as text; undefined when it is a number in range. */
export function parameterProblem(spec: ParameterSpec, text: string): string | undefined {
  const range =
    spec.unit === '%'
      ? `${String(spec.min)}%–${String(spec.max)}%`
      : `${String(spec.min)}–${String(spec.max)} ${spec.unit}`
  if (text.trim() === '') return `请填写${spec.label}（${range}）`
  const value = Number(text)
  if (!Number.isFinite(value) || value < spec.min || value > spec.max) return `${spec.label}须在 ${range}之间`
  if (spec.integer && !Number.isInteger(value)) return `${spec.label}须为整数`
  return undefined
}
