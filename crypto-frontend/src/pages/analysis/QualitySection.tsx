import { useQuery } from '@tanstack/react-query'

import {
  analysisQueries,
  READINESS_TEXT,
  type DecisionQuality,
  type KpiFigure,
  type SourceQuality,
} from '@/domains/analysis'
import type { Platform } from '@/shared/lib/platform'
import { ReadPanel } from '@/shared/ui'

import { bpsText, countText, numberText, percentText, shareText, timeText, UNKNOWN } from './format'

interface Cell {
  label: string
  value: string
}

interface SourceLine {
  source: string
  cells: readonly Cell[]
}

const msText = (ms: number | undefined): string => (ms === undefined ? UNKNOWN : `${numberText(ms / 1000, 1)} 秒`)

const signedPct = (value: number | undefined): string =>
  value === undefined ? UNKNOWN : `${value > 0 ? '+' : value < 0 ? '−' : ''}${numberText(Math.abs(value) * 100)}pct`

/** The KPI report as one row per source of decisions, each with its own figures. */
function linesOf(quality: DecisionQuality): readonly SourceLine[] {
  const f = (name: KpiFigure): number | undefined => quality.figure(name)
  const evaluated = f('paperTradingDirectionEvaluatedCount')
  const risk = f('paperTradingRiskEvaluatedCount')
  return [
    {
      source: '告警反馈',
      cells: [
        { label: '反馈', value: `${countText(f('totalDecisions'))} 条` },
        { label: '采纳率', value: shareText(f('acceptedRecommendationRate'), 2) },
        {
          label: '采纳 / 拒绝 / 存疑',
          value: `${countText(f('acceptCount'))} / ${countText(f('rejectCount'))} / ${countText(f('unsureCount'))}`,
        },
        { label: 'MTTD', value: msText(f('mttdMs')) },
      ],
    },
    {
      source: '研判对话',
      cells: [
        { label: '回复', value: `${countText(f('agentChatCount'))} 条` },
        { label: '有证据', value: shareText(f('agentGroundedRate'), 2) },
        { label: '可追踪', value: shareText(f('agentTraceableRate'), 2) },
        {
          label: '反馈',
          value: `${countText(f('agentFeedbackCount'))} 条 · 有用 ${shareText(f('agentHelpfulRate'), 2)} · 误导 ${countText(f('agentMisleadingCount'))}`,
        },
        { label: '采纳参考', value: shareText(f('agentAdoptionRate'), 2) },
      ],
    },
    {
      source: '建议级闭环',
      cells: [
        {
          label: '建议 / 事实',
          value: `${countText(f('decisionQualitySuggestionCount'))} / ${countText(f('decisionQualityFactCount'))}`,
        },
        { label: '反馈闭合', value: shareText(f('decisionQualityFeedbackLinkedRate'), 2) },
        { label: '结果关联', value: shareText(f('decisionQualityOutcomeLinkedRate'), 2) },
        { label: '证据交互', value: shareText(f('decisionQualityEvidenceLinkedRate'), 2) },
        {
          label: '评估完成',
          value: `${shareText(f('decisionQualityOutcomeEvaluationCoverageRate'), 2)} · 时序异常 ${shareText(f('decisionQualityOutcomeEvaluationInvalidRate'), 2)}`,
        },
        {
          label: '平均滞后 / 最新完成',
          value: `${msText(f('decisionQualityAvgOutcomeEvaluationLagMs'))} / ${
            f('decisionQualityLatestOutcomeEvaluatedAtMs') === undefined ||
            f('decisionQualityLatestOutcomeEvaluatedAtMs') === 0
              ? '无'
              : timeText(f('decisionQualityLatestOutcomeEvaluatedAtMs'))
          }`,
        },
        {
          label: '合成占比',
          value: `${shareText(f('decisionQualitySyntheticOutcomeRate'), 2)}（上限 ${shareText(f('decisionQualityMaxSyntheticOutcomeRate'), 0)}）`,
        },
      ],
    },
    {
      source: '模拟盘信号',
      cells: [
        {
          label: '信号 / 结果',
          value: `${countText(f('paperTradingSignalCount'))} / ${countText(f('paperTradingOutcomeCount'))}`,
        },
        { label: '实时', value: shareText(f('paperTradingRealtimeRate'), 2) },
        { label: '可回放', value: shareText(f('paperTradingTraceableRate'), 2) },
        {
          label: '方向命中',
          value:
            evaluated === undefined || evaluated <= 0
              ? '无评估样本'
              : `${shareText(f('paperTradingDirectionHitRate'), 2)}（${countText(evaluated)} 条）`,
        },
        {
          label: '风险越界',
          value:
            risk === undefined || risk <= 0
              ? '无评估样本'
              : `${shareText(f('paperTradingRiskBreachRate'), 2)}（阈值 ${percentText(f('paperTradingRiskBreachThresholdPct'))}）`,
        },
        {
          label: '均收 / 回撤',
          value: `${percentText(f('paperTradingAvgReturnPct'))} / ${percentText(f('paperTradingAvgMaxDrawdownPct'))}`,
        },
      ],
    },
  ]
}

/** The fixed-horizon replay: unavailable, no sample yet, or its figures — never invented zeros. */
function FixedHorizonLine({ quality }: { quality: DecisionQuality }): React.JSX.Element {
  const fixed = quality.fixedHorizon
  if (fixed.state === 'unavailable') {
    return (
      <p className="text-xs text-warning-fg">
        固定窗口读模型不可用 · {fixed.reason ?? 'fixed_horizon_read_model_unavailable'}
      </p>
    )
  }
  if (fixed.state === 'no-sample') {
    return <p className="text-xs text-text-3">固定窗口暂无回放样本 · 待 REALTIME_KLINE 1m entry/exit bar 闭合</p>
  }
  return (
    <p className="text-xs text-text-2 tabular">
      固定窗口 {countText(fixed.count)} 条 / 命中 {shareText(fixed.hitRate, 2)} · 1m 均收 {bpsText(fixed.avgReturnBps)}{' '}
      / 对齐 {bpsText(fixed.avgAlignedReturnBps)} / MAE{' '}
      {fixed.avgMaeBps === undefined ? UNKNOWN : `${numberText(fixed.avgMaeBps)} bps`}
    </p>
  )
}

function SourceRows({ sources }: { sources: readonly SourceQuality[] }): React.JSX.Element {
  return (
    <table className="w-full text-xs tabular">
      <caption className="pb-1 text-left text-text-3">按决策来源分层（相对上一窗口的变化在括号中）</caption>
      <thead className="text-left text-text-3">
        <tr>
          <th className="py-1 font-normal">来源</th>
          <th className="py-1 text-right font-normal">建议</th>
          <th className="py-1 text-right font-normal">结果关联</th>
          <th className="py-1 text-right font-normal">命中率</th>
          <th className="py-1 text-right font-normal">对齐收益</th>
          <th className="py-1 text-right font-normal">MAE / P95</th>
          <th className="py-1 text-right font-normal">合成</th>
          <th className="py-1 font-normal">状态</th>
        </tr>
      </thead>
      <tbody>
        {sources.map((row) => {
          const closed = row.outcomeLinkedCount !== undefined && row.outcomeLinkedCount > 0
          return (
            <tr key={row.source} className="border-t border-rule">
              <th scope="row" className="py-1 text-left font-medium text-text-1">
                {row.source}
              </th>
              <td className="py-1 text-right">{countText(row.suggestionCount)}</td>
              <td className="py-1 text-right">
                {shareText(row.outcomeLinkedRate, 2)}（{signedPct(row.outcomeLinkedRateDelta)}）
              </td>
              <td className="py-1 text-right">
                {closed ? `${shareText(row.outcomeHitRate, 2)}（${signedPct(row.outcomeHitRateDelta)}）` : '质量未闭合'}
              </td>
              <td className="py-1 text-right">
                {closed ? `${bpsText(row.avgAlignedReturnBps)}（${bpsText(row.avgAlignedReturnBpsDelta)}）` : '—'}
              </td>
              <td className="py-1 text-right">
                {closed ? `${numberText(row.avgMaeBps)} / ${numberText(row.p95MaeBps)} bps` : '—'}
              </td>
              <td className="py-1 text-right">{shareText(row.syntheticOutcomeRate, 2)}</td>
              <td className="py-1">
                {row.readiness === undefined ? '未评估' : (READINESS_TEXT[row.readiness] ?? row.readiness)}
              </td>
            </tr>
          )
        })}
      </tbody>
    </table>
  )
}

function QualityView({ quality }: { quality: DecisionQuality }): React.JSX.Element {
  const { scope } = quality
  return (
    <div className="flex flex-col gap-4">
      <p className="text-xs text-text-2">
        只读状态{' '}
        <span className="font-medium text-text-1">
          {quality.readiness === undefined ? '未评估' : (READINESS_TEXT[quality.readiness] ?? quality.readiness)}
        </span>
        {quality.readinessReason !== undefined && ` · ${quality.readinessReason}`} · 样本阈值{' '}
        {countText(quality.figure('decisionQualityMinSuggestionCount'))} · 范围 {scope.symbol ?? '全部交易对'} /{' '}
        {scope.horizonMinutes === undefined || scope.horizonMinutes === 'ALL' ? '全部窗口' : `${scope.horizonMinutes}m`}{' '}
        / {scope.lookbackHours === undefined || scope.lookbackHours === 'ALL' ? '全部历史' : `${scope.lookbackHours}h`}{' '}
        / {scope.anchor === 'OUTCOME_EVALUATED_AT_MS' ? '完成时间' : '触发时间'}
      </p>
      <div className="overflow-x-auto">
        <table className="w-full text-sm">
          <caption className="sr-only">决策质量：来源 × 指标</caption>
          <tbody>
            {linesOf(quality).map((line) => (
              <tr key={line.source} className="border-t border-rule align-top">
                <th scope="row" className="w-28 py-2 pr-4 text-left font-medium text-text-1">
                  {line.source}
                </th>
                <td className="py-2">
                  <dl className="grid grid-cols-1 gap-x-6 gap-y-1 sm:grid-cols-2 xl:grid-cols-3">
                    {line.cells.map((cell) => (
                      <div key={cell.label} className="flex gap-2 text-xs">
                        <dt className="text-text-3">{cell.label}</dt>
                        <dd className="m-0 text-text-1 tabular">{cell.value}</dd>
                      </div>
                    ))}
                  </dl>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <FixedHorizonLine quality={quality} />
      {quality.sources.length > 0 && <SourceRows sources={quality.sources} />}
    </div>
  )
}

export interface QualitySectionProps {
  platform: Platform
  symbol: string
  timeframe: string
}

/** Decision-quality KPIs: ADMIN and OPS only; the page renders this only for them. */
export function QualitySection({ platform, symbol, timeframe }: QualitySectionProps): React.JSX.Element {
  const read = useQuery(analysisQueries.decisionQuality(platform, symbol, timeframe))
  return (
    <ReadPanel
      id="analysis-quality"
      title="决策质量"
      question={`近 72 小时 · 结果窗口随周期 ${timeframe}`}
      read={read}
      subject="决策质量"
    >
      {(data) => <QualityView quality={data} />}
    </ReadPanel>
  )
}
