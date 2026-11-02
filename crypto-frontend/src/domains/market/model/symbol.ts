/**
 * Trading pairs as the platform names them: `BASE-QUOTE`, upper case (`BTC-USDT`). This is the one place
 * a pair typed by a person, carried in a URL or sent by the backend is put into that form.
 */

/** Quote currencies the platform knows, used to split a pair written without a separator (`ETHBTC`). */
const KNOWN_QUOTES = ['USDT', 'USDC', 'BTC', 'ETH'] as const

/**
 * `symbol` as `BASE-QUOTE`, or undefined when it cannot be read as a pair. Separators `_`, `/` and `-`
 * are all accepted; without one, the longest known quote currency (or one of `quotes`) that ends it
 * splits it.
 */
export function normalizeSymbol(symbol: string, quotes: readonly string[] = []): string | undefined {
  const text = symbol.trim().toUpperCase().replaceAll(/[_/]/g, '-')
  if (!/^[A-Z0-9-]+$/.test(text)) return undefined
  if (text.includes('-')) {
    const [base, quote, ...rest] = text.split('-')
    return base !== undefined && base !== '' && quote !== undefined && quote !== '' && rest.length === 0
      ? `${base}-${quote}`
      : undefined
  }
  const candidates = [...new Set([...quotes.map((quote) => quote.toUpperCase()), ...KNOWN_QUOTES])].toSorted(
    (a, b) => b.length - a.length,
  )
  const quote = candidates.find((candidate) => text.endsWith(candidate) && text.length > candidate.length)
  return quote === undefined ? undefined : `${text.slice(0, -quote.length)}-${quote}`
}

/** The base and quote currency of a normalized pair. */
export function partsOf(symbol: string): { base: string; quote: string } {
  const [base = symbol, quote = ''] = symbol.split('-')
  return { base, quote }
}
