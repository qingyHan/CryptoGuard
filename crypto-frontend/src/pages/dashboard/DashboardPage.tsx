import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'

import { COINS, type CandleInterval } from '@/domains/market'
import type { Platform } from '@/shared/lib/platform'
import { CopilotLaunchButton } from '@/domains/cognition'
import { ErrorState, Notice, PageHeader } from '@/shared/ui'

import { AlertsSection } from './AlertsSection'
import { MarketSection } from './MarketSection'
import { PipelineSection } from './PipelineSection'
import { QualitySection } from './QualitySection'
import { useDashboard, type SourceFailure } from './use-dashboard'
import { verdictOf } from './verdict'
import { VerdictBand } from './VerdictBand'

const failureList = (failures: readonly SourceFailure[]): string =>
  failures.map((failure) => (failure.denied ? `${failure.label}（无权访问）` : failure.label)).join('、')

/** The candle widths the dashboard offers; the first is the default. */
const DASHBOARD_INTERVALS: readonly CandleInterval[] = ['1m', '5m', '1h', '1d']

export interface DashboardPageProps {
  platform: Platform
  /** The coin of the price chart, as written in the address; Bitcoin when absent or not one offered. */
  symbol: string | undefined
  /** The candle width, as written in the address; one minute when absent or not one offered. */
  interval: string | undefined
  onSymbol: (symbol: string) => void
  onInterval: (interval: CandleInterval) => void
}

/**
 * What a read brings for the verdict: nothing when its latest attempt failed. What an earlier read
 * brought may no longer hold, and the verdict must not say all is well on it.
 */
const current = <T,>(view: { data: T | undefined; failed: boolean }): T | undefined =>
  view.failed ? undefined : view.data

/**
 * The operations dashboard: is the system and the market trustworthy now, and is there anything to
 * handle first. Every source is read on its own; one that fails is named and the rest stay on screen.
 * The coin and candle width of the price chart live in the address, so a view can be linked to.
 */
export function DashboardPage({
  platform,
  symbol,
  interval,
  onSymbol,
  onInterval,
}: DashboardPageProps): React.JSX.Element {
  const coin = COINS.find((each) => each.symbol === symbol)?.symbol ?? 'BTC-USDT'
  const width = DASHBOARD_INTERVALS.find((each) => each === interval) ?? '1m'
  const data = useDashboard(platform, coin, width)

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
    pipeline: current(data.pipeline),
    incident: current(data.incident),
    quality: current(data.quality),
    sources: current(data.sources),
    backlog: current(data.backlog),
  })

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="运行总览"
        actions={
          <CopilotLaunchButton
            input={{
              kind: 'OPERATIONS',
              symbol: coin,
              sourceRoute: '/dashboard',
              label: '来自运行总览',
              initialMessage: '请结合项目运行态、数据新鲜度、质量门禁和当前行情，给出只读风险研判。',
            }}
          />
        }
      />
      <VerdictBand verdict={verdict} />
      {data.failures.length > 0 && (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="部分数据暂不可用">
          {failureList(data.failures)}。其余数据照常显示；不可用的部分保留上次读到的内容。
        </Notice>
      )}
      <div className="grid grid-cols-1 gap-6 xl:grid-cols-[minmax(0,2fr)_minmax(20rem,1fr)]">
        <MarketSection
          tickers={data.tickers}
          btc={data.btc}
          eth={data.eth}
          symbol={coin}
          onSymbol={onSymbol}
          interval={width}
          onInterval={onInterval}
          candles={data.candles.data}
          candlesFailed={data.candles.failed}
        />
        <AlertsSection
          backlog={data.backlog.data}
          backlogFailed={data.backlog.failed}
          unread={data.unread.data}
          latest={data.latest.data}
          latestFailed={data.latest.failed}
        />
      </div>
      <PipelineSection
        pipeline={data.pipeline.data}
        pipelineFailed={data.pipeline.failed}
        latency={data.latency.data}
        latencyFailed={data.latency.failed}
        sources={data.sources.data}
        backlog={data.backlog.data}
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
