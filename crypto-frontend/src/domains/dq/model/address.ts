/**
 * What the workbench shows, as its address holds it: the conditions on quarantined rows, the open tab
 * and the suspect source. Every condition applies as soon as it is chosen; a value the address holds
 * but cannot be read is left out rather than failing the page.
 */
import { normalizeSymbol } from '@/domains/market/model'

import { EXCHANGES, REASON_CODES, reasonCodeOf } from './codes'
import type { DqQuery } from './quarantine'

export type DqTab = 'rows' | 'suspects' | 'timeline'

const DQ_TABS: readonly DqTab[] = ['rows', 'suspects', 'timeline']

/** The address as the route keeps it: text, read here. */
export interface DqSearch {
  symbol?: string | undefined
  exchange?: string | undefined
  reason?: string | undefined
  tab?: string | undefined
  /** The suspect source the suspects are narrowed to. */
  source?: string | undefined
}

export interface DqAddress {
  query: DqQuery
  tab: DqTab
  source: string | undefined
}

const sourceOf = (text: string | undefined): string | undefined => {
  const name = text?.trim()
  return name !== undefined && /^[A-Za-z0-9_.-]{2,32}$/.test(name) ? name : undefined
}

export function dqAddressOf(search: DqSearch): DqAddress {
  const exchange = search.exchange?.trim().toLowerCase()
  const reason = search.reason === undefined ? undefined : reasonCodeOf(search.reason)
  return {
    query: {
      symbol: search.symbol === undefined || search.symbol.trim() === '' ? undefined : normalizeSymbol(search.symbol),
      exchange: EXCHANGES.some((each) => each.value === exchange) ? exchange : undefined,
      reasonCode: REASON_CODES.some((each) => each.code === reason) ? reason : undefined,
    },
    tab: DQ_TABS.find((tab) => tab === search.tab) ?? 'rows',
    source: sourceOf(search.source),
  }
}

/** The address of a view: defaults are left out, so the plain address is the default view. */
export function dqSearchOf(address: DqAddress): DqSearch {
  return {
    symbol: address.query.symbol,
    exchange: address.query.exchange,
    reason: address.query.reasonCode,
    tab: address.tab === 'rows' ? undefined : address.tab,
    source: address.source,
  }
}

export const hasConditions = (query: DqQuery): boolean =>
  query.symbol !== undefined || query.exchange !== undefined || query.reasonCode !== undefined
