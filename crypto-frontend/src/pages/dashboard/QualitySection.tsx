import {
  explainReason,
  INCIDENT_STATE_TEXT,
  REMEDIATION_ACTION_TEXT,
  type QualityIncident,
  type QualitySnapshot,
  type Remediation,
  type TrendPoint,
} from '@/domains/monitor'
import { remediationEvidencePending, RemediationMeasures } from '@/domains/dq'
import { TimeSeriesChart, type ChartTone } from '@/shared/charts'
import { useNow } from '@/shared/lib/clock'
import { formatAge, formatPercent } from '@/shared/lib/format'

import { TONE_CLASS } from './tone'
import type { CriterionTone } from './verdict'

const INCIDENT_TONE: Readonly<Record<QualityIncident['state'], CriterionTone>> = {
  pass: 'ok',
  watch: 'warning',
  alert: 'critical',
  starting: 'unknown',
  unknown: 'unknown',
}

const LIFECYCLE_TEXT: Readonly<Record<QualityIncident['lifecycle'], string>> = {
  open: '事件进行中',
  mitigating: '处置中',
  recovering: '恢复中',
  acknowledged: '已确认',
  closed: '已关闭',
  unknown: '生命周期未知',
}

/** A share 0–1 as a percentage, or `—` when unknown. */
const share = (value: number | undefined): string => (value === undefined ? '—' : formatPercent(value))

function Trend({
  label,
  points,
  failed,
  tone,
}: {
  label: string
  points: TrendPoint[] | undefined
  failed: boolean
  tone: ChartTone
}): React.JSX.Element {
  const latest = points?.at(-1)
  return (
    <div className="flex h-full min-w-0 flex-col gap-2">
      <div className="flex items-baseline justify-between gap-2">
        <h3 className="text-xs font-medium text-text-3">{label}</h3>
        {latest !== undefined && (
          <span className="text-sm font-semibold text-text-1 tabular">{formatPercent(latest.value)}</span>
        )}
      </div>
      {points === undefined || points.length === 0 ? (
        <p className="grid min-h-36 flex-1 place-items-center rounded-panel bg-ink-0 text-sm text-text-3">
          {failed ? `${label}暂不可用` : points === undefined ? '读取中…' : '最近一小时没有数据'}
        </p>
      ) : (
        <TimeSeriesChart
          label={label}
          summary={`${label}，最近 ${String(points.length)} 分钟，最新 ${formatPercent(latest?.value ?? 0)}`}
          series={[{ id: label, kind: 'area', tone, points }]}
          height={144}
          // As tall as the figures beside it, so both halves of the panel end together.
          fill
          valueFormat={(value) => formatPercent(value, 0)}
          range={{ min: 0, max: 1 }}
        />
      )}
    </div>
  )
}

export interface QualitySectionProps {
  quality: QualitySnapshot | undefined
  incident: QualityIncident | undefined
  incidentFailed: boolean
  remediation: Remediation | undefined
  remediationFailed: boolean
  qualityTrend: TrendPoint[] | undefined
  qualityTrendFailed: boolean
  coverageTrend: TrendPoint[] | undefined
  coverageTrendFailed: boolean
}

/**
 * Data quality: the incident the backend keeps while quality is at risk (whether someone has to act,
 * and why, in words), the automatic remediation in force, the current rates and the last hour. Anything
 * the backend does not give is said to be unknown; nothing defaults to a reassuring value.
 */
export function QualitySection(props: QualitySectionProps): React.JSX.Element {
  const { quality, incident, remediation } = props
  const now = useNow()
  const tone = TONE_CLASS[incident === undefined ? 'unknown' : INCIDENT_TONE[incident.state]]
  const action = remediation?.action
  return (
    <section
      id="dashboard-quality"
      aria-labelledby="dashboard-quality-title"
      className="grid scroll-mt-28 gap-6 rounded-panel bg-ink-1 p-6 shadow-panel lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]"
    >
      <div className="flex flex-col gap-5">
        <h2 id="dashboard-quality-title" className="text-md font-semibold text-text-1">
          数据质量
        </h2>
        {incident === undefined ? (
          <p className="text-sm text-text-3">
            {props.incidentFailed ? '质量事件暂不可用，无法判断当前质量状态' : '读取中…'}
          </p>
        ) : (
          <div className="flex flex-col gap-2">
            <p className={`text-xl leading-tight font-bold ${tone.text}`}>{INCIDENT_STATE_TEXT[incident.state]}</p>
            <p className="flex flex-wrap gap-x-3 gap-y-1 text-sm text-text-2">
              <span>{LIFECYCLE_TEXT[incident.lifecycle]}</span>
              {incident.operatorActionRequired === true && (
                <span className="font-semibold text-warning-fg">需要人工确认</span>
              )}
              {incident.at !== undefined && <span className="text-text-3">更新于 {formatAge(incident.at, now)}</span>}
            </p>
            {incident.reasons.length > 0 && (
              <ul aria-label="原因" className="flex flex-col gap-1 text-sm text-text-1">
                {incident.reasons.map((reason) => (
                  <li key={reason} className="flex gap-2">
                    <span aria-hidden="true" className={`mt-2 size-1.5 shrink-0 rounded-full ${tone.fill}`} />
                    {explainReason(reason)}
                  </li>
                ))}
              </ul>
            )}
          </div>
        )}
        {/* The four rates and the automatic remediation side by side, one row where there is room. */}
        <dl className="grid grid-cols-2 gap-x-6 gap-y-3 text-sm sm:grid-cols-5 lg:grid-cols-3 xl:grid-cols-5">
          {[
            ['质量分', share(quality?.avgScore)],
            ['覆盖率', share(quality?.coverage)],
            ['缺失率', share(quality?.missingRate)],
            ['异常率', share(quality?.outlierRate)],
          ].map(([term, value]) => (
            <div key={term}>
              <dt className="text-xs text-text-3">{term}</dt>
              <dd className="font-semibold text-text-1 tabular">{value}</dd>
            </div>
          ))}
          <div className="min-w-0">
            <dt className="text-xs text-text-3">自动处置</dt>
            {remediation === undefined ? (
              <dd className="text-text-3">{props.remediationFailed ? '处置状态暂不可用' : '读取中…'}</dd>
            ) : (
              <dd className="text-text-1">
                {action === undefined ? '动作未知' : (REMEDIATION_ACTION_TEXT[action] ?? action)}
                {remediation.impactedSymbols.length > 0 && (
                  <span className="text-text-2">
                    ，观测到 {remediation.impactedSymbols.map((row) => row.symbol).join('、')}
                  </span>
                )}
              </dd>
            )}
          </div>
        </dl>
        {remediationEvidencePending(remediation?.evidence) && (
          <p className="text-sm text-warning-fg">处置证据待核对；已有措施按各自原定期限到期。</p>
        )}
        {remediation?.measures !== undefined && remediation.measures.length > 0 && (
          <RemediationMeasures measures={remediation.measures} now={now} />
        )}
      </div>
      <div className="grid grid-cols-1 gap-5 sm:grid-cols-2 lg:grid-cols-1 xl:grid-cols-2">
        <Trend label="质量分趋势" points={props.qualityTrend} failed={props.qualityTrendFailed} tone="brand" />
        <Trend label="源覆盖率趋势" points={props.coverageTrend} failed={props.coverageTrendFailed} tone="consensus" />
      </div>
    </section>
  )
}
