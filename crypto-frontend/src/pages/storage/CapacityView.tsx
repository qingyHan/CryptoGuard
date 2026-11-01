import {
  bytesText,
  exhaustionOf,
  riskDescription,
  RISK_TEXT,
  TREND_RANGES,
  TREND_SAMPLE_LIMIT,
  type Exhaustion,
  type RiskLevel,
  type StorageOverview,
  type StorageRisk,
  type TrendDays,
  type TrendPoint,
} from '@/domains/storage'
import { TimeSeriesChart, type ChartSeries } from '@/shared/charts'
import { KeyValueList, SegmentedControl, StatStrip, Tag } from '@/shared/ui'

import { dateText, percentText, usageText } from './format'

const RISK_TONE: Readonly<Record<RiskLevel, 'critical' | 'warning' | 'ok' | 'info' | 'neutral'>> = {
  critical: 'critical',
  warn: 'warning',
  healthy: 'ok',
  unknown: 'info',
  disabled: 'neutral',
}

/** The edge of the conclusion, in the level's colour. */
const RISK_RULE: Readonly<Record<RiskLevel, string>> = {
  critical: 'border-critical-fg',
  warn: 'border-warning-fg',
  healthy: 'border-consensus-fg',
  unknown: 'border-rule-strong',
  disabled: 'border-rule-strong',
}

/** The lower of the two limits in use: whichever is reached first triggers the level. */
function limitOf(rate: number | undefined, total: number | undefined, budget: number | undefined): number | undefined {
  const byRate = rate === undefined || rate === 0 || total === undefined ? undefined : rate * total
  const limits = [byRate, budget].filter((limit) => limit !== undefined)
  return limits.length === 0 ? undefined : Math.min(...limits)
}

function RiskConclusion({ risk }: { risk: StorageRisk }): React.JSX.Element {
  const text = RISK_TEXT[risk.level]
  const budgets = risk.warnBytes !== undefined || risk.criticalBytes !== undefined
  return (
    <div className={`flex min-w-0 flex-col gap-4 border-l-2 pl-4 ${RISK_RULE[risk.level]}`}>
      <div className="flex flex-col gap-1.5">
        <div className="flex flex-wrap items-center gap-2">
          <h3 className="text-lg font-semibold tracking-tight text-text-1">{text.title}</h3>
          <Tag tone={RISK_TONE[risk.level]}>{text.label}</Tag>
        </div>
        <p className="text-sm text-text-2">{riskDescription(risk)}</p>
      </div>
      <KeyValueList
        items={[
          { key: '审计状态', value: risk.auditStatus },
          {
            key: '数据卷磁盘占用',
            value: <span className="tabular">{usageText(risk.usedBytes, risk.totalBytes)}</span>,
          },
          { key: '当前使用率', value: <span className="tabular">{percentText(risk.usageRate)}</span> },
          {
            key: '使用率阈值',
            value: (
              <span className="tabular">
                {percentText(risk.warnRate)} / {percentText(risk.criticalRate)}
              </span>
            ),
          },
        ]}
      />
      {budgets && (
        <p className="text-xs text-text-3">
          另启用绝对占用预算：预警 {risk.warnBytes === undefined ? '未启用' : bytesText(risk.warnBytes)} / 高危{' '}
          {risk.criticalBytes === undefined ? '未启用' : bytesText(risk.criticalBytes)}。任一阈值达到即触发。
        </p>
      )}
    </div>
  )
}

function exhaustionText(exhaustion: Exhaustion): string {
  if (exhaustion.kind === 'estimate')
    return `按当前增速（每天约 ${bytesText(exhaustion.bytesPerDay)}），预计 ${dateText(exhaustion.at)} 前后写满数据卷`
  if (exhaustion.kind === 'not-growing') return '所选范围内数据卷用量没有增长，无法估计写满时间'
  if (exhaustion.kind === 'too-short') return '样本跨度不足 24 小时，无法估计写满时间'
  return '数据卷容量或用量未采集，无法估计写满时间'
}

const EMPTY_TREND = '数据采集中……趋势按 5 分钟采样持久化，运行一段时间后回看本图。'

function VolumeTrend({
  points,
  risk,
  days,
  onDays,
  state,
}: {
  points: readonly TrendPoint[] | undefined
  risk: StorageRisk
  days: TrendDays
  onDays: (days: TrendDays) => void
  state: 'reading' | 'failed' | 'read'
}): React.JSX.Element {
  const samples = points?.filter((point) => point.volume !== undefined) ?? []
  const warnLimit = limitOf(risk.warnRate, risk.totalBytes, risk.warnBytes)
  const criticalLimit = limitOf(risk.criticalRate, risk.totalBytes, risk.criticalBytes)
  const first = samples[0]?.at
  const last = samples.at(-1)?.at
  const level = (id: string, tone: 'warning' | 'critical', value: number | undefined): ChartSeries[] =>
    value === undefined || first === undefined || last === undefined
      ? []
      : [
          {
            id,
            kind: 'line',
            tone,
            points: [
              { at: first, value },
              { at: last, value },
            ],
          },
        ]
  const series: ChartSeries[] = [
    {
      id: '数据卷占用',
      kind: 'area',
      tone: 'brand',
      points: samples.map((point) => ({ at: point.at, value: point.volume })),
    },
    ...level('预警阈值', 'warning', warnLimit),
    ...level('高危阈值', 'critical', criticalLimit),
  ]
  const exhaustion = exhaustionOf(points ?? [], risk.totalBytes)
  const range = TREND_RANGES.find((each) => each.days === days)?.label ?? ''
  return (
    <div className="flex min-w-0 flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-sm font-medium text-text-1">数据卷用量趋势</h3>
        <SegmentedControl
          label="趋势范围"
          name="storage-trend-range"
          value={String(days)}
          options={TREND_RANGES.map((each) => ({ value: String(each.days), label: each.label }))}
          onChange={(next) => {
            const chosen = TREND_RANGES.find((each) => String(each.days) === next)
            if (chosen !== undefined) onDays(chosen.days)
          }}
        />
      </div>
      {samples.length < 2 ? (
        <p className="grid h-56 place-items-center rounded-panel bg-ink-0 px-6 text-center text-sm text-text-3">
          {state === 'failed' ? '用量趋势暂不可用' : state === 'reading' ? '读取中…' : EMPTY_TREND}
        </p>
      ) : (
        <TimeSeriesChart
          label="数据卷用量趋势"
          summary={`数据卷用量，最近${range}共 ${String(samples.length)} 个样本，最新 ${bytesText(samples.at(-1)?.volume)}${
            warnLimit === undefined ? '' : `，预警阈值 ${bytesText(warnLimit)}`
          }${criticalLimit === undefined ? '' : `，高危阈值 ${bytesText(criticalLimit)}`}`}
          series={series}
          height={224}
          valueFormat={bytesText}
          {...(risk.totalBytes === undefined ? {} : { range: { min: 0, max: risk.totalBytes } })}
          interactive
        />
      )}
      <ul aria-label="趋势说明" className="flex flex-col gap-1 text-xs text-text-3">
        {samples.length >= 2 && (
          <li className="flex flex-wrap gap-x-4">
            <span>
              <span aria-hidden="true" className="mr-1.5 inline-block h-0.5 w-3 bg-brand align-middle" />
              数据卷占用
            </span>
            {warnLimit !== undefined && (
              <span>
                <span aria-hidden="true" className="mr-1.5 inline-block h-0.5 w-3 bg-warning-fg align-middle" />
                预警阈值 {bytesText(warnLimit)}
              </span>
            )}
            {criticalLimit !== undefined && (
              <span>
                <span aria-hidden="true" className="mr-1.5 inline-block h-0.5 w-3 bg-critical-fg align-middle" />
                高危阈值 {bytesText(criticalLimit)}
              </span>
            )}
          </li>
        )}
        {state === 'read' && (
          <li className="text-text-2">{exhaustionText(exhaustion)}。按所选范围的样本做线性拟合，只作量级参考。</li>
        )}
        {(points?.length ?? 0) >= TREND_SAMPLE_LIMIT && (
          <li>后端每次最多返回 {String(TREND_SAMPLE_LIMIT)} 个样本（约 10 天），更早的样本未包含在内。</li>
        )}
      </ul>
    </div>
  )
}

export interface CapacityViewProps {
  overview: StorageOverview
  trend: readonly TrendPoint[] | undefined
  trendState: 'reading' | 'failed' | 'read'
  days: TrendDays
  onDays: (days: TrendDays) => void
}

/** The main answer: how full the data volume is, how it got there and when it will be full. */
export function CapacityView({ overview, trend, trendState, days, onDays }: CapacityViewProps): React.JSX.Element {
  return (
    <div className="@container">
      <div className="grid gap-6 @4xl:grid-cols-[minmax(0,22rem)_minmax(0,1fr)]">
        <RiskConclusion risk={overview.risk} />
        <VolumeTrend points={trend} risk={overview.risk} days={days} onDays={onDays} state={trendState} />
      </div>
    </div>
  )
}

const STORES = [
  { key: 'mysql', label: 'MySQL', note: '库表空间估算' },
  { key: 'clickhouse', label: 'ClickHouse', note: '当前库 active parts' },
  { key: 'kafka', label: 'Kafka', note: '日志目录' },
  { key: 'lakehouse', label: 'Lakehouse', note: '数据目录' },
] as const

type StoreKey = (typeof STORES)[number]['key']

const storeBytes = (overview: StorageOverview, key: StoreKey): number | undefined =>
  ({
    mysql: overview.mysqlBytes,
    clickhouse: overview.clickhouseBytes,
    kafka: overview.kafkaBytes,
    lakehouse: overview.lakehouseBytes,
  })[key]

/** Each store's own figure and, where it has samples, its own line on its own scale. */
export function StoreUsage({
  overview,
  trend,
}: {
  overview: StorageOverview
  trend: readonly TrendPoint[] | undefined
}): React.JSX.Element {
  const drawn = STORES.flatMap((store) => {
    const points = (trend ?? []).flatMap((point) => {
      const value = point[store.key]
      return value === undefined ? [] : [{ at: point.at, value }]
    })
    return points.length < 2 ? [] : [{ ...store, points }]
  })
  return (
    <div className="flex flex-col gap-4">
      <StatStrip
        stats={STORES.map((store) => {
          const bytes = storeBytes(overview, store.key)
          return {
            label: store.label,
            value: bytesText(bytes),
            note: bytes === undefined ? '未配置采集路径或采样失败' : store.note,
          }
        })}
      />
      <p className="text-xs text-text-3">
        {overview.measurementScope ?? 'MySQL 为库表空间估算，ClickHouse 为当前库 active parts。'}
        整盘占用包含其他数据，不能与库表用量相加。未挂载或采样失败显示「未采集」。
      </p>
      {drawn.length > 0 && (
        <div className="@container">
          <ul aria-label="分层用量趋势" className="grid gap-4 @2xl:grid-cols-2">
            {drawn.map((store) => (
              <li key={store.key} className="flex min-w-0 flex-col gap-2">
                <div className="flex items-baseline justify-between gap-2">
                  <h3 className="text-xs font-medium text-text-3">{store.label}</h3>
                  <span className="text-sm font-semibold text-text-1 tabular">
                    {bytesText(store.points.at(-1)?.value)}
                  </span>
                </div>
                <TimeSeriesChart
                  label={`${store.label} 用量趋势`}
                  summary={`${store.label} 用量，共 ${String(store.points.length)} 个样本，最新 ${bytesText(store.points.at(-1)?.value)}`}
                  series={[{ id: store.label, kind: 'line', tone: 'brand', points: store.points }]}
                  height={120}
                  valueFormat={bytesText}
                />
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  )
}
