import { useMemo } from 'react'

import {
  RULE_TRIAL_STATUS_TEXT,
  RULE_UNKNOWN_REASON_TEXT,
  utcSecondText,
  type Replay,
  type RuleTrial,
} from '@/domains/cognition'
import { TimeSeriesChart, type ChartMarker, type ChartSeries } from '@/shared/charts'
import { formatNumber } from '@/shared/lib/format'
import { KeyValueList, Markdown, ScrollArea, Tag } from '@/shared/ui'

import type { Message } from './conversation'

const fullTime = (at: number): string => new Date(at).toLocaleString('zh-CN', { hour12: false })

const RSI_RANGE = { min: 0, max: 100 }

/** The moment of the replay nearest to `at`: a mark must sit on a point of the line. */
function nearestOf(times: readonly number[], at: number | undefined): number | undefined {
  if (at === undefined) return undefined
  let nearest: number | undefined
  for (const time of times) if (nearest === undefined || Math.abs(time - at) < Math.abs(nearest - at)) nearest = time
  return nearest
}

/** The real and the counterfactual track: price above, RSI below, the removed trade marked on both. */
export function ReplayCharts({ replay }: { replay: Replay }): React.JSX.Element {
  const charts = useMemo(() => {
    const mark = nearestOf(replay.times, replay.targetAt)
    const marked: { markers?: readonly ChartMarker[] } =
      mark === undefined
        ? {}
        : { markers: [{ at: mark, position: 'on', shape: 'circle', tone: 'warning', text: '剔除点' }] }
    const track = (values: readonly number[]) => replay.times.map((at, index) => ({ at, value: values[index] }))
    const price: readonly ChartSeries[] = [
      { id: 'real', kind: 'line', tone: 'brand', points: track(replay.realPrices), ...marked },
      { id: 'counterfactual', kind: 'line', tone: 'warning', points: track(replay.counterfactualPrices) },
    ]
    const rsi: readonly ChartSeries[] = [
      { id: 'real', kind: 'line', tone: 'brand', points: track(replay.realRsi), ...marked },
      { id: 'counterfactual', kind: 'line', tone: 'warning', points: track(replay.counterfactualRsi) },
    ]
    return { price, rsi }
  }, [replay])
  if (replay.times.length === 0) {
    return <p className="rounded-control bg-ink-2 px-3 py-2 text-xs text-text-2">反事实回放轨迹为空。</p>
  }
  const first = replay.times[0] ?? 0
  const last = replay.times.at(-1) ?? first
  return (
    <div className="flex flex-col gap-2">
      <p className="flex flex-wrap items-center gap-3 text-xs text-text-2">
        <span className="flex items-center gap-1.5">
          <span aria-hidden="true" className="h-0.5 w-4 bg-brand" />
          真实
        </span>
        <span className="flex items-center gap-1.5">
          <span aria-hidden="true" className="h-0.5 w-4 bg-warning-fg" />
          剔除该笔交易后
        </span>
        <span className="tabular">
          {fullTime(first)} — {fullTime(last)}
        </span>
      </p>
      <TimeSeriesChart
        label="价格：真实与反事实"
        summary={`${String(replay.times.length)} 个时刻的真实价格与剔除该笔交易后的价格`}
        series={charts.price}
        height={180}
        valueFormat={(value) => formatNumber(value)}
      />
      <TimeSeriesChart
        label="RSI：真实与反事实"
        summary="同一时段的真实 RSI 与剔除该笔交易后的 RSI，0–100"
        series={charts.rsi}
        height={150}
        range={RSI_RANGE}
        valueFormat={(value) => formatNumber(value, 0)}
      />
    </div>
  )
}

function RuleTrialReport({ trial }: { trial: RuleTrial }): React.JSX.Element {
  const unknown = '未提供'
  return (
    <div className="flex flex-col gap-2">
      <KeyValueList
        items={[
          { key: '状态', value: RULE_TRIAL_STATUS_TEXT.get(trial.status) ?? '未识别状态' },
          {
            key: '引擎',
            value:
              trial.engine === 'DETERMINISTIC_IR_V2_APPROXIMATION' ? '历史 K 线近似评估' : (trial.engine ?? unknown),
          },
          { key: '样本 K 线', value: trial.sampleBars === undefined ? unknown : `${String(trial.sampleBars)} 根` },
          { key: '指标未知', value: trial.unknownBars === undefined ? unknown : `${String(trial.unknownBars)} 根` },
          {
            key: '可读数据时长',
            value: trial.observedDays === undefined ? unknown : `${formatNumber(trial.observedDays, 1)} 天`,
          },
          { key: '匹配次数', value: trial.totalTriggers === undefined ? unknown : String(trial.totalTriggers) },
          {
            key: '日均触发',
            value:
              trial.status === 'INCOMPLETE_DATA'
                ? '数据不完整，无法确定'
                : trial.perDay === undefined
                  ? unknown
                  : formatNumber(trial.perDay),
          },
        ]}
      />
      {trial.unknownReasons.length > 0 && (
        <ul className="list-disc pl-5 text-xs text-text-2">
          {trial.unknownReasons.map(({ reason, count }) => (
            <li key={reason}>
              {RULE_UNKNOWN_REASON_TEXT.get(reason) ?? '其他指标未知原因'}：{String(count)} 项
            </li>
          ))}
        </ul>
      )}
      {trial.diagnostics !== undefined && <p className="text-xs text-text-2">诊断：{trial.diagnostics}</p>}
      {trial.limitations.length > 0 && (
        <ul className="list-disc pl-5 text-xs text-text-2">
          {trial.limitations.map((limitation) => (
            <li key={limitation}>{limitation}</li>
          ))}
        </ul>
      )}
      {trial.matchedAt.length > 0 && (
        <details className="text-xs">
          <summary className="cursor-pointer text-text-2">触发时刻 {trial.matchedAt.length} 个</summary>
          <ol className="mt-1 flex flex-col gap-0.5 tabular">
            {trial.matchedAt.map((at) => (
              <li key={at}>{fullTime(at)}</li>
            ))}
          </ol>
        </details>
      )}
    </div>
  )
}

type LocalMessage = Extract<Message, { role: 'rule' | 'replay' }>

/** A `/rule` or `/replay` result: worked out here, never saved with the session, no feedback. */
export function LocalResult({ message, running }: { message: LocalMessage; running: boolean }): React.JSX.Element {
  return (
    <article
      aria-label={message.role === 'rule' ? '规则试算结果' : '反事实回放结果'}
      className="flex flex-col gap-2 rounded-control border border-dashed border-rule-strong p-3"
    >
      <p className="flex flex-wrap items-center gap-2 text-xs text-text-3">
        <Tag>本地结果 · 未保存到会话</Tag>
        <span className="ml-auto tabular">{new Date(message.at).toLocaleTimeString('zh-CN', { hour12: false })}</span>
      </p>
      {message.role === 'rule' ? (
        <>
          <h3 className="text-sm font-semibold text-text-1">规则试算（受限近似评估）</h3>
          <p className="text-xs text-text-2">
            在后端可读到的近期 K 线上近似评估，不等价于 Flink 生产执行，也不表示规则已部署。
          </p>
          {message.compiled !== undefined && (
            <details className="text-xs">
              <summary className="cursor-pointer text-text-2">编译后的 CEP 规则</summary>
              <ScrollArea
                preformatted
                label="编译后的 CEP 规则"
                className="mt-1 max-h-64 overflow-auto rounded-control bg-ink-2 p-2 whitespace-pre-wrap"
              >
                {message.compiled}
              </ScrollArea>
            </details>
          )}
          {message.trial !== undefined && <RuleTrialReport trial={message.trial} />}
        </>
      ) : (
        <>
          <h3 className="text-sm font-semibold text-text-1">反事实回放</h3>
          <p className="text-xs break-all text-text-2">
            剔除交易 {message.txHash} · 目标时刻 {fullTime(message.targetAt)}（发送为 UTC{' '}
            {utcSecondText(message.targetAt)}）
          </p>
          {message.replay !== undefined && (
            <>
              <p className="flex flex-wrap items-center gap-2 text-xs">
                <Tag tone={message.replay.causalClaim ? 'warning' : 'neutral'}>
                  {message.replay.causalClaim ? '声明因果' : '仅相关'}
                </Tag>
                <span className="text-text-3">敏感性分析，不是因果估计</span>
              </p>
              <ReplayCharts replay={message.replay} />
              {message.replay.narrative !== '' && <Markdown>{message.replay.narrative}</Markdown>}
            </>
          )}
        </>
      )}
      {running && <p className="text-xs text-text-3">正在计算…</p>}
      {message.failure !== undefined && <p className="text-sm text-warning-fg">{message.failure}</p>}
    </article>
  )
}
