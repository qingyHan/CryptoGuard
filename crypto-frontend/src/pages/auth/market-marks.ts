/**
 * Official marks of the coins the collector follows and the exchanges it reads (@web3icons/core),
 * as image URLs: the marks come as SVG text, and an `<img>` shows them without inserting markup.
 */
import binance from '@web3icons/core/svgs/exchanges/background/binance.svg.js'
import bybit from '@web3icons/core/svgs/exchanges/background/bybit.svg.js'
import okx from '@web3icons/core/svgs/exchanges/background/okx.svg.js'
import BNB from '@web3icons/core/svgs/tokens/branded/BNB.svg.js'
import BTC from '@web3icons/core/svgs/tokens/branded/BTC.svg.js'
import ETH from '@web3icons/core/svgs/tokens/branded/ETH.svg.js'
import SOL from '@web3icons/core/svgs/tokens/branded/SOL.svg.js'

const imageOf = (svg: string): string => `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`

/** The symbols the collector follows (crypto-collector application.yml), in the order offered. */
export const COINS = [
  { symbol: 'BTC-USDT', base: 'BTC', name: 'Bitcoin', mark: imageOf(BTC) },
  { symbol: 'ETH-USDT', base: 'ETH', name: 'Ethereum', mark: imageOf(ETH) },
  { symbol: 'BNB-USDT', base: 'BNB', name: 'BNB', mark: imageOf(BNB) },
  { symbol: 'SOL-USDT', base: 'SOL', name: 'Solana', mark: imageOf(SOL) },
] as const

const EXCHANGES: Readonly<Record<string, { label: string; mark: string }>> = {
  binance: { label: 'Binance', mark: imageOf(binance) },
  okx: { label: 'OKX', mark: imageOf(okx) },
  bybit: { label: 'Bybit', mark: imageOf(bybit) },
}

/** How an exchange the backend names is shown; one without a known mark gets none. */
export function exchangeOf(name: string): { label: string; mark: string | undefined } {
  const known = EXCHANGES[name]
  return known ?? { label: name.charAt(0).toUpperCase() + name.slice(1), mark: undefined }
}

/** The order exchanges are listed in: the known ones first, as the collector lists them. */
export const exchangeOrder = (name: string): number => {
  const index = Object.keys(EXCHANGES).indexOf(name)
  return index === -1 ? Number.MAX_SAFE_INTEGER : index
}
