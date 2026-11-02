/**
 * The strategy types and their parameters, in one place: the form, the summary and the checks are all
 * read from here. The backend accepts eight types but checks only that some parameter is present, so
 * the ranges here are the only ones a value meets before it reaches the engine. The four
 * types the baseline could create are offered for new strategies; the other four come from older
 * records. Two of those the engine runs as their newer twin (volume and whale alerts), so their
 * parameters are that twin's and are edited the same way; the other two it never runs, so they are
 * kept as they are and cannot be switched on.
 */
import { numberIn } from '@/shared/lib/fields'

export interface ParameterSpec {
  key: string
  label: string
  /** Written after the value: 「%」「分钟」. */
  unit: string
  min: number
  max: number
  step: number
  /** Decimals shown and accepted. */
  digits: number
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
  /** The engine monitors it; one it does not cannot be switched on. */
  executes: boolean
  parameters: readonly ParameterSpec[]
}

const threshold = (label: string): ParameterSpec => ({
  key: 'threshold',
  label,
  unit: '%',
  min: 0.1,
  max: 50,
  step: 0.1,
  digits: 1,
  defaultValue: 5,
  description: '在时间窗口内的价格变动幅度达到该百分比时触发',
})

const current = { creatable: true, editable: true, executes: true } as const

const timeWindow: ParameterSpec = {
  key: 'timeWindow',
  label: '时间窗口',
  unit: '分钟',
  min: 1,
  max: 1440,
  step: 1,
  digits: 0,
  defaultValue: 60,
  description: '计算价格变动的回看时长',
}

const volume: readonly ParameterSpec[] = [
  {
    key: 'multiplier',
    label: '倍数',
    unit: '倍',
    min: 1,
    max: 10,
    step: 0.1,
    digits: 1,
    defaultValue: 3,
    description: '当前成交量达到基准均值的该倍数时触发',
  },
  {
    key: 'baseWindow',
    label: '基准窗口',
    unit: '小时',
    min: 1,
    max: 168,
    step: 1,
    digits: 0,
    defaultValue: 24,
    description: '计算成交量基准均值的回看时长',
  },
]

const whale: readonly ParameterSpec[] = [
  {
    key: 'minAmount',
    label: '最小金额',
    unit: 'USDT',
    min: 10_000,
    max: 10_000_000,
    step: 10_000,
    digits: 0,
    defaultValue: 100_000,
    description: '单笔成交额不低于该金额时触发',
  },
]

/** An older type the engine runs as its newer twin: edited like it, never offered anew. */
const twin = { creatable: false, editable: true, executes: true } as const
/** An older type the engine does not run. */
const unrun = { creatable: false, editable: false, executes: false } as const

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
  { type: 'PRICE_ALERT', label: '价格预警（旧类型）', tone: 'neutral', ...unrun, parameters: [] },
  {
    type: 'VOLUME_ALERT',
    label: '成交量预警（旧类型）',
    tone: 'neutral',
    ...twin,
    parameters: volume,
  },
  { type: 'WHALE_ALERT', label: '巨鲸预警（旧类型）', tone: 'neutral', ...twin, parameters: whale },
  { type: 'VOLATILITY_ALERT', label: '波动率预警（旧类型）', tone: 'neutral', ...unrun, parameters: [] },
]

export const CREATABLE_TYPES = STRATEGY_TYPES.filter((each) => each.creatable)

/** The type of `name`; a type the backend does not know is shown by its name, kept as stored and not run. */
export function typeOf(name: string): StrategyType {
  return (
    STRATEGY_TYPES.find((each) => each.type === name) ?? {
      type: name,
      label: name,
      tone: 'neutral',
      ...unrun,
      parameters: [],
    }
  )
}

/** A type's default parameters: what a new strategy of it starts with. */
export const defaultsOf = (type: StrategyType): Readonly<Record<string, number>> =>
  Object.fromEntries(type.parameters.map((spec) => [spec.key, spec.defaultValue]))

const valueText = (value: number, spec: ParameterSpec): string =>
  value.toLocaleString('en-US', { maximumFractionDigits: Math.max(spec.digits, 2) })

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
      ? `${spec.label} ${valueText(value, spec)}${spec.unit === '%' ? '%' : ` ${spec.unit}`}`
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
  const scaled = value * 10 ** spec.digits
  if (Math.abs(scaled - Math.round(scaled)) > 1e-9) {
    return spec.digits === 0 ? `${spec.label}须为整数` : `${spec.label}最多 ${String(spec.digits)} 位小数`
  }
  return undefined
}
