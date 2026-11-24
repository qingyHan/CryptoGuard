import { useMemo } from 'react'

import {
  DRIFT_TEXT,
  GOVERNANCE_TEXT,
  reasonText,
  type DriftReport,
  type GovernanceDecision,
  type Outcomes,
  type SignalTimeline,
} from '@/domains/analysis'
import { TimeSeriesChart, type ChartMarker, type ChartSeries } from '@/shared/charts'
import { KeyValueList, Tag } from '@/shared/ui'

import { bpsText, countText, numberText, shareText, timeText, UNKNOWN } from './format'
import { StaleNote } from './StaleNote'

const SCORE_RANGE = { min: 0, max: 1 }

const MARK: Readonly<Record<'BUY' | 'SELL' | 'HOLD', Omit<ChartMarker, 'at'>>> = {
  BUY: { position: 'below', shape: 'arrow-up', tone: 'up' },
  SELL: { position: 'above', shape: 'arrow-down', tone: 'down' },
  HOLD: { position: 'on', shape: 'circle', tone: 'brand' },
}

/** The model's scores over time, oldest first, each signal marked by its side. */
export function SignalTimelineView({ timeline }: { timeline: SignalTimeline }): React.JSX.Element {
  const series = useMemo((): readonly ChartSeries[] => {
    // A mark sits on a point of the line, so a signal without a score is counted but not marked.
    const markers = timeline.signals.flatMap((signal) =>
      signal.score === undefined ? [] : [{ at: signal.at, ...MARK[signal.side] }],
    )
    return [
      {
        id: 'score',
        kind: 'line',
        tone: 'brand',
        points: timeline.signals.map((signal) => ({ at: signal.at, value: signal.score })),
        markers,
      },
    ]
  }, [timeline])
  if (timeline.signals.length === 0) {
    return <p className="text-sm text-text-3">当前交易对与周期还没有模型信号。</p>
  }
  const counts = { BUY: 0, SELL: 0, HOLD: 0 }
  for (const signal of timeline.signals) counts[signal.side] += 1
  const latest = timeline.signals.at(-1)
  return (
    <div className="flex flex-col gap-2">
      <p className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-text-2 tabular">
        <span>模型 {timeline.model ?? UNKNOWN}</span>
        <span>周期 {timeline.timeframe ?? UNKNOWN}</span>
        <span>
          买入 {counts.BUY} · 卖出 {counts.SELL} · 观望 {counts.HOLD}
        </span>
        {latest !== undefined && (
          <span>
            最新 {timeText(latest.at)} {latest.side}
          </span>
        )}
      </p>
      <StaleNote at={latest?.at} what="模型信号" />
      <TimeSeriesChart
        label="模型信号时间线"
        summary={`${String(timeline.signals.length)} 个信号，买入 ${String(counts.BUY)}、卖出 ${String(counts.SELL)}、观望 ${String(counts.HOLD)}，评分 0–1`}
        series={series}
        height={180}
        range={SCORE_RANGE}
        valueFormat={(value) => numberText(value, 2)}
      />
    </div>
  )
}

function horizonText(horizon: Outcomes['horizon']): string {
  if (horizon.kind === 'unknown') return UNKNOWN
  if (horizon.kind === 'one') return `${String(horizon.minutes)} 分钟`
  return `多个窗口（${horizon.minutes.map((minutes) => `${String(minutes)} 分钟`).join('、')}）`
}

/** How the model's past signals turned out. */
export function OutcomesView({ outcomes }: { outcomes: Outcomes }): React.JSX.Element {
  return (
    <div className="flex flex-col gap-3">
      <KeyValueList
        items={[
          {
            key: '事实口径',
            value:
              outcomes.pathType === 'COMPARE'
                ? '模型对比路径'
                : outcomes.pathType === 'ACTIVE'
                  ? '线上生效路径'
                  : UNKNOWN,
          },
          { key: '评估窗口', value: horizonText(outcomes.horizon) },
          {
            key: '命中 / 失误 / 中性',
            value: `${countText(outcomes.hitCount)} / ${countText(outcomes.missCount)} / ${countText(outcomes.neutralCount)}`,
          },
          { key: '命中率', value: shareText(outcomes.hitRate, 2) },
          {
            key: '样本',
            value: `${countText(outcomes.sampleCount)} 条 · 已观测 ${countText(outcomes.observedCount)} 条`,
          },
          {
            key: '证据覆盖',
            value: `${shareText(outcomes.coverage, 2)} · 合成占比 ${shareText(outcomes.syntheticExposure, 2)}`,
          },
          { key: '平均收益', value: bpsText(outcomes.avgReturnBps) },
          { key: '方向对齐收益', value: bpsText(outcomes.avgAlignedReturnBps) },
          {
            key: '最大不利波动',
            value: outcomes.avgMaxAdverseBps === undefined ? UNKNOWN : `${numberText(outcomes.avgMaxAdverseBps)} bps`,
          },
          {
            key: '指标口径',
            // The provenance is one long code; it may break anywhere rather than widen the page.
            value: (
              <span className="break-all">
                {`${outcomes.metricScope === 'OBSERVED_OUTCOME' ? '观测结果' : outcomes.metricScope === undefined ? UNKNOWN : '推断解释'} · ${outcomes.provenance ?? UNKNOWN}`}
              </span>
            ),
          },
        ]}
      />
      {outcomes.rows.length === 0 && <p className="text-sm text-text-3">评估结果尚未回填；等待目标窗口结束后再看。</p>}
    </div>
  )
}

const DRIFT_TONE = { STABLE: 'ok', WARNING: 'warning', ALERT: 'critical' } as const

/** Feature drift, newest first, by the backend's own states and the thresholds it judged them by. */
export function DriftView({ drift }: { drift: DriftReport }): React.JSX.Element {
  const { thresholds } = drift
  const rule =
    thresholds === undefined
      ? '后端没有给出判定阈值。'
      : `判定：漂移分不低于 ${numberText(thresholds.warn, 2)} 为预警，不低于 ${numberText(thresholds.alert, 2)} 为告警${
          thresholds.windowMinutes === undefined ? '' : `（窗口 ${String(thresholds.windowMinutes)} 分钟）`
        }。`
  if (drift.readings.length === 0)
    return (
      <div className="flex flex-col gap-1">
        <p className="text-sm text-text-3">尚未积累漂移样本。</p>
        <p className="text-xs text-text-3">{rule}</p>
      </div>
    )
  const recent = drift.readings.toReversed().slice(0, 8)
  const latest = recent[0]
  return (
    <div className="flex flex-col gap-2">
      <p className="text-xs text-text-3">{rule}</p>
      {latest !== undefined && (
        <p className="flex items-center gap-2 text-sm text-text-2">
          最新
          <Tag tone={latest.status === undefined ? 'neutral' : DRIFT_TONE[latest.status]}>
            {latest.status === undefined ? '状态未知' : DRIFT_TEXT[latest.status]}
          </Tag>
          <span className="tabular">漂移分 {numberText(latest.score, 4)}</span>
        </p>
      )}
      <table className="w-full text-xs tabular">
        <thead className="text-left text-text-3">
          <tr>
            <th className="py-1 font-normal">时间</th>
            <th className="py-1 text-right font-normal">漂移分</th>
            <th className="py-1 text-right font-normal">RSI / MACD / 波动偏移</th>
            <th className="py-1 text-right font-normal">状态</th>
          </tr>
        </thead>
        <tbody>
          {recent.map((reading) => (
            <tr key={reading.at} className="border-t border-rule">
              <td className="py-1">{timeText(reading.at)}</td>
              <td className="py-1 text-right">{numberText(reading.score, 4)}</td>
              <td className="py-1 text-right">
                {numberText(reading.rsiShift, 3)} / {numberText(reading.macdShift, 3)} /{' '}
                {numberText(reading.volShift, 3)}
              </td>
              <td className="py-1 text-right">{reading.status === undefined ? '未知' : DRIFT_TEXT[reading.status]}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

/** The governance decision in words, with its reasons. */
export function GovernanceView({ governance }: { governance: GovernanceDecision }): React.JSX.Element {
  return (
    <div className="flex flex-col gap-2">
      <p className="flex flex-wrap items-center gap-2 text-sm">
        <Tag
          tone={
            governance.status === 'ROLLBACK_TO_CHAMPION' || governance.status === 'MANUAL_REVIEW'
              ? 'warning'
              : 'neutral'
          }
        >
          {governance.status === undefined ? UNKNOWN : (GOVERNANCE_TEXT[governance.status] ?? governance.status)}
        </Tag>
        <span className="text-text-2">
          在用 {governance.selectedModel ?? UNKNOWN} · 冠军 {governance.champion ?? UNKNOWN} · 挑战者{' '}
          {governance.challenger ?? UNKNOWN}
        </span>
      </p>
      {governance.reasons.length > 0 && (
        <ul className="flex flex-wrap gap-1.5">
          {governance.reasons.map((reason) => (
            <li key={reason}>
              <Tag>{reasonText(reason)}</Tag>
            </li>
          ))}
        </ul>
      )}
      <p className="text-xs text-text-3">漂移、后验与治理按交易对评估，不随页面周期变化。</p>
    </div>
  )
}
