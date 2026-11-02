import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'

import { analysisQueries, type Attribution } from '@/domains/analysis'
import { ApiError } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { Button, ErrorState, KeyValueList, TextField } from '@/shared/ui'

import { countText, numberText, percentText, usdText } from './format'

function AttributionView({ attribution }: { attribution: Attribution }): React.JSX.Element {
  const ret = attribution.totalReturn
  return (
    <div className="flex flex-col gap-4">
      <div className="grid gap-x-8 gap-y-4 md:grid-cols-2">
        <KeyValueList
          items={[
            {
              key: '总收益率',
              value: (
                <span className={ret === undefined ? '' : ret >= 0 ? 'text-up-fg' : 'text-down-fg'}>
                  {percentText(ret)}
                </span>
              ),
            },
            { key: '最大回撤', value: percentText(attribution.maxDrawdown) },
            { key: '胜率', value: percentText(attribution.winRate) },
            { key: 'Profit Factor', value: numberText(attribution.profitFactor) },
            { key: 'Sharpe', value: numberText(attribution.sharpe) },
          ]}
        />
        <KeyValueList
          items={[
            {
              key: '交易次数',
              value: `${countText(attribution.tradeCount)}（盈 ${countText(attribution.winningTrades)} / 亏 ${countText(attribution.losingTrades)}）`,
            },
            { key: '毛利 / 毛损', value: `${usdText(attribution.grossProfit)} / ${usdText(attribution.grossLoss)}` },
            { key: '总手续费', value: usdText(attribution.totalFees) },
            { key: '总滑点成本', value: usdText(attribution.totalSlippage) },
            {
              key: '盈亏分布',
              value: `最小 ${usdText(attribution.pnl.min)} · P50 ${usdText(attribution.pnl.p50)} · P90 ${usdText(attribution.pnl.p90)} · 最大 ${usdText(attribution.pnl.max)}`,
            },
          ]}
        />
      </div>
      {attribution.bySignal.length > 0 && (
        <table className="w-full text-xs tabular">
          <caption className="pb-1 text-left text-text-3">信号贡献（只统计卖出成交）</caption>
          <thead className="text-left text-text-3">
            <tr>
              <th className="py-1 font-normal">信号</th>
              <th className="py-1 text-right font-normal">次数</th>
              <th className="py-1 text-right font-normal">利润</th>
              <th className="py-1 text-right font-normal">胜率</th>
            </tr>
          </thead>
          <tbody>
            {attribution.bySignal.map((row) => (
              <tr key={row.signal} className="border-t border-rule">
                <td className="py-1">{row.signal}</td>
                <td className="py-1 text-right">{countText(row.count)}</td>
                <td
                  className={`py-1 text-right ${row.profit === undefined ? '' : row.profit >= 0 ? 'text-up-fg' : 'text-down-fg'}`}
                >
                  {usdText(row.profit, true)}
                </td>
                <td className="py-1 text-right">{percentText(row.winRate)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  )
}

function RunReport({ platform, runId }: { platform: Platform; runId: string }): React.JSX.Element {
  const read = useQuery(analysisQueries.attribution(platform, runId))
  if (read.isPending) return <p className="text-sm text-text-3">正在读取回测 {runId} 的归因…</p>
  if (read.isError) {
    const missing = read.error instanceof ApiError && (read.error.status === 404 || read.error.code === 40002)
    return (
      <ErrorState
        title={missing ? `未找到回测 ${runId}` : '回测归因读取失败'}
        {...(missing
          ? {}
          : {
              onRetry: () => {
                void read.refetch()
              },
            })}
      >
        {missing ? '请核对 Run ID；只能查看自己有权访问的回测。' : undefined}
      </ErrorState>
    )
  }
  return <AttributionView attribution={read.data} />
}

export interface AttributionSectionProps {
  platform: Platform
  /** The run in the address (`?run=`), if any. */
  runId: string | undefined
  onRun: (runId: string | undefined) => void
}

/** Where a backtest run's profit came from; the run lives in the address so it can be linked to. */
export function AttributionSection({ platform, runId, onRun }: AttributionSectionProps): React.JSX.Element {
  const [draft, setDraft] = useState(runId ?? '')
  return (
    <div className="flex flex-col gap-4">
      <form
        className="flex flex-wrap items-end gap-2"
        onSubmit={(event) => {
          event.preventDefault()
          const value = draft.trim()
          onRun(value === '' ? undefined : value)
        }}
      >
        <div className="min-w-64 flex-1">
          <TextField
            label="回测 Run ID"
            value={draft}
            onChange={(event) => {
              setDraft(event.target.value)
            }}
          />
        </div>
        <Button type="submit" variant="secondary" disabled={draft.trim() === ''}>
          查看归因
        </Button>
      </form>
      {runId === undefined ? (
        <p className="text-sm text-text-3">输入回测的 Run ID，查看其收益来源。</p>
      ) : (
        <RunReport platform={platform} runId={runId} />
      )}
    </div>
  )
}
