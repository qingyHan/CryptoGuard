import { useQuery } from '@tanstack/react-query'

import { comparisonOf, useFusedQuote, type Ticker } from '@/domains/market'
import { monitorQueries } from '@/domains/monitor'
import { useView } from '@/shared/lib/errors'

import { PriceChart, type PriceChartProps } from './PriceChart'
import { QuoteHeader } from './QuoteHeader'
import { SourceComparison } from './SourceComparison'

export interface MarketQuotePanelsProps extends Omit<PriceChartProps, 'quote'> {
  live: boolean
  ticker: Ticker | undefined
}

/** Subscribe here so a quote updates its readout, chart and source comparison without rerunning the workbench. */
export function MarketQuotePanels({ live, ticker, ...chart }: MarketQuotePanelsProps): React.JSX.Element {
  const { platform, symbol } = chart
  const snapshot = useFusedQuote(platform, symbol, live)
  const sources = useView(useQuery(monitorQueries.sources(platform)))
  const quote = snapshot.quote?.symbol === symbol ? snapshot.quote : undefined
  const comparison = quote === undefined ? undefined : comparisonOf(quote, quote.detail)

  return (
    <>
      <QuoteHeader
        symbol={symbol}
        quote={quote}
        quoteFailed={snapshot.failed}
        quoteUnavailable={snapshot.unavailable}
        ticker={ticker}
        comparison={comparison}
      />
      <PriceChart {...chart} quote={quote} />
      <SourceComparison
        symbol={symbol}
        comparison={comparison}
        snapshotFailed={snapshot.failed || snapshot.stale}
        sources={sources}
      />
    </>
  )
}
