import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useState } from 'react'

import type { CandleInterval } from '@/domains/market'
import type { Platform } from '@/shared/lib/platform'
import { ErrorState, Notice, PageHeader } from '@/shared/ui'

import { AlertsSection } from './AlertsSection'
import { MarketSection } from './MarketSection'
import { PipelineSection } from './PipelineSection'
import { QualitySection } from './QualitySection'
import { useDashboard, type SourceFailure } from './use-dashboard'
import { verdictOf } from './verdict'
import { VerdictBand } from './VerdictBand'

const failureText = (failures: readonly SourceFailure[]): string =>
  failures.map((failure) => (failure.denied ? `${failure.label}（无权访问）` : failure.label)).join('、')

/**
 * The operations dashboard: is the system and the market trustworthy now, and is there anything to
 * handle first. Every source is read on its own; one that fails is named and the rest stay on screen.
 */
export function DashboardPage({ platform }: { platform: Platform }): React.JSX.Element {
  const [symbol, setSymbol] = useState('BTC-USDT')
  const [interval, setInterval] = useState<CandleInterval>('1m')
  const data = useDashboard(platform, symbol, interval)

  if (data.allFailed) {
    return (
      <div className="px-4 pt-8 pb-20 lg:px-8">
        <PageHeader title="运行总览" />
        <ErrorState title="运行总览的数据源均不可用" onRetry={data.retry}>
          请确认后端服务正在运行后重试；登录状态不受影响。
        </ErrorState>
      </div>
    )
  }

  const verdict = verdictOf({
    pipeline: data.pipeline.data,
    incident: data.incident.data,
    quality: data.quality.data,
    sources: data.sources.data,
    statistics: data.statistics.data,
  })

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader title="运行总览" />
      <VerdictBand verdict={verdict} />
      {data.failures.length > 0 && (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="部分数据暂不可用">
          {failureText(data.failures)}。其余数据照常显示；不可用的部分保留上次读到的内容。
        </Notice>
      )}
      <div className="grid gap-6 xl:grid-cols-[minmax(0,2fr)_minmax(20rem,1fr)]">
        <MarketSection
          btc={data.btc}
          eth={data.eth}
          symbol={symbol}
          onSymbol={setSymbol}
          interval={interval}
          onInterval={setInterval}
          candles={data.candles.data}
          candlesFailed={data.candles.failed}
        />
        <AlertsSection
          statistics={data.statistics.data}
          statisticsFailed={data.statistics.failed}
          latest={data.latest.data}
          latestFailed={data.latest.failed}
        />
      </div>
      <PipelineSection
        pipeline={data.pipeline.data}
        pipelineFailed={data.pipeline.failed}
        sources={data.sources.data}
        statistics={data.statistics.data}
      />
      <QualitySection
        quality={data.quality.data}
        incident={data.incident.data}
        incidentFailed={data.incident.failed}
        remediation={data.remediation.data}
        remediationFailed={data.remediation.failed}
        qualityTrend={data.qualityTrend.data}
        qualityTrendFailed={data.qualityTrend.failed}
        coverageTrend={data.coverageTrend.data}
        coverageTrendFailed={data.coverageTrend.failed}
      />
      <p className="text-2xs text-text-3">
        图表由{' '}
        <a
          href="https://www.tradingview.com/"
          target="_blank"
          rel="noopener noreferrer"
          className="underline decoration-text-3/40 underline-offset-2 hover:text-text-2"
        >
          TradingView Lightweight Charts
          <span className="sr-only">（新标签页）</span>
        </a>{' '}
        绘制
      </p>
    </div>
  )
}
