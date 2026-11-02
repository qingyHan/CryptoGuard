/**
 * What the page shows, as its address holds it: which view (configured pairs or candidates) and each
 * view's conditions. A condition the address holds but cannot be read falls back to its default.
 */

export type SymbolView = 'configured' | 'candidates'

export const PAGE_SIZES = [10, 20, 50, 100] as const
type PageSize = (typeof PAGE_SIZES)[number]

export interface ConfiguredQuery {
  /** Part of the pair; the backend matches it anywhere in the symbol. */
  keyword: string | undefined
  status: 'active' | 'inactive' | undefined
  page: number
  size: PageSize
}

export interface CandidateQuery {
  keyword: string | undefined
  quoteCurrency: string | undefined
  /** The fewest exchanges that must list a candidate, 1–5. */
  minExchanges: number
  /** Only candidates not yet configured. */
  onlyMissing: boolean
}

/** The address as the route keeps it: text, read here. */
export interface SymbolSearch {
  view?: string | undefined
  q?: string | undefined
  status?: string | undefined
  page?: string | undefined
  size?: string | undefined
  ck?: string | undefined
  quote?: string | undefined
  min?: string | undefined
  scope?: string | undefined
}

export interface SymbolAddress {
  view: SymbolView
  configured: ConfiguredQuery
  candidates: CandidateQuery
}

const DEFAULT_SIZE: PageSize = 20

const keywordOf = (text: string | undefined): string | undefined => {
  const keyword = text?.trim().toUpperCase()
  return keyword === undefined || keyword === '' || keyword.length > 32 ? undefined : keyword
}

const wholeIn = (text: string | undefined, min: number, max: number): number | undefined => {
  const value = Number(text)
  return Number.isInteger(value) && value >= min && value <= max ? value : undefined
}

export function symbolAddressOf(search: SymbolSearch): SymbolAddress {
  const quote = search.quote?.trim().toUpperCase()
  return {
    view: search.view === 'candidates' ? 'candidates' : 'configured',
    configured: {
      keyword: keywordOf(search.q),
      status: search.status === 'active' || search.status === 'inactive' ? search.status : undefined,
      page: wholeIn(search.page, 1, 100_000) ?? 1,
      size: PAGE_SIZES.find((size) => String(size) === search.size) ?? DEFAULT_SIZE,
    },
    candidates: {
      keyword: keywordOf(search.ck),
      quoteCurrency: quote !== undefined && /^[A-Z0-9]{2,10}$/.test(quote) ? quote : undefined,
      minExchanges: wholeIn(search.min, 1, 5) ?? 1,
      onlyMissing: search.scope !== 'all',
    },
  }
}

/** The address of a view; defaults are left out, so the plain address is the default view. */
export function symbolSearchOf(address: SymbolAddress): SymbolSearch {
  const { configured, candidates } = address
  return {
    view: address.view === 'configured' ? undefined : address.view,
    q: configured.keyword,
    status: configured.status,
    page: configured.page === 1 ? undefined : String(configured.page),
    size: configured.size === DEFAULT_SIZE ? undefined : String(configured.size),
    ck: candidates.keyword,
    quote: candidates.quoteCurrency,
    min: candidates.minExchanges === 1 ? undefined : String(candidates.minExchanges),
    scope: candidates.onlyMissing ? undefined : 'all',
  }
}

/** The backend's parameters for a page of configured pairs. */
export function configuredParams(query: ConfiguredQuery): Readonly<Record<string, string>> {
  const params: Record<string, string> = { current: String(query.page), size: String(query.size) }
  if (query.keyword !== undefined) params['symbol'] = query.keyword
  if (query.status !== undefined) params['isActive'] = String(query.status === 'active')
  return params
}

/** The backend's parameters for candidates; `enabledOnly` false lists every exchange, active or not. */
export function candidateParams(query: CandidateQuery): Readonly<Record<string, string>> {
  const params: Record<string, string> = {
    onlyMissing: String(query.onlyMissing),
    enabledOnly: 'false',
    minExchangeCount: String(query.minExchanges),
  }
  if (query.keyword !== undefined) params['keyword'] = query.keyword
  if (query.quoteCurrency !== undefined) params['quoteCurrency'] = query.quoteCurrency
  return params
}
