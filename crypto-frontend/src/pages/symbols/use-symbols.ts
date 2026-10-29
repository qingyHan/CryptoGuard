import { useQuery, type UseQueryResult } from '@tanstack/react-query'
import { useEffect, useRef, useState, type RefObject } from 'react'

import {
  symbolQueries,
  type Candidate,
  type CandidateQuery,
  type ConfiguredQuery,
  type QuoteCurrency,
  type SymbolPage,
  type SymbolView,
} from '@/domains/symbols'
import { isAccessDenied } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'

export interface SymbolsView {
  page: UseQueryResult<SymbolPage>
  collectable: UseQueryResult<number>
  /** Candidates not yet configured, whatever the candidate view's conditions: the funnel's first count. */
  missing: UseQueryResult<Candidate[]>
  /** Candidates under the candidate view's conditions; read only while that view is shown. */
  candidates: UseQueryResult<Candidate[]>
  quoteCurrencies: UseQueryResult<QuoteCurrency[]>
  /** The account may not read the configuration: nothing is shown and nothing can be changed. */
  denied: boolean
  /** When the page was last refused; a write sent before it is not trusted. */
  deniedAt: RefObject<number | undefined>
}

/** When a read was refused, if its latest attempt was. */
const refusedAt = (read: UseQueryResult): number | undefined =>
  read.isError && isAccessDenied(read.error) ? read.errorUpdatedAt : undefined

/**
 * The page's reads. The configured pairs and the funnel's counts are read for both views; candidates
 * and quote currencies only while the candidates are shown. A refusal of any of them refuses the whole
 * page — every pair-configuration endpoint has the same rule — and only a successful read of the
 * configured pairs after it lifts the refusal: the others say nothing about the account on their own.
 */
export function useSymbols(
  platform: Platform,
  view: SymbolView,
  configured: ConfiguredQuery,
  candidateQuery: CandidateQuery,
): SymbolsView {
  const page = useQuery(symbolQueries.page(platform, configured))
  const collectable = useQuery(symbolQueries.collectable(platform))
  // The funnel counts the candidates not yet configured, whatever the candidate view's conditions.
  const missing = useQuery(
    symbolQueries.candidates(platform, {
      keyword: undefined,
      quoteCurrency: undefined,
      minExchanges: 1,
      onlyMissing: true,
    }),
  )
  const candidates = useQuery({
    ...symbolQueries.candidates(platform, candidateQuery),
    enabled: view === 'candidates',
  })
  const quoteCurrencies = useQuery({ ...symbolQueries.quoteCurrencies(platform), enabled: view === 'candidates' })

  const latestRefusal = Math.max(
    ...[page, collectable, missing, candidates, quoteCurrencies].map((read) => refusedAt(read) ?? 0),
  )
  const [refusal, setRefusal] = useState<number | undefined>(undefined)
  if (latestRefusal > 0 && latestRefusal !== refusal && (refusal === undefined || latestRefusal > refusal))
    setRefusal(latestRefusal)
  const denied = refusal !== undefined && page.dataUpdatedAt <= refusal
  const deniedAt = useRef<number | undefined>(undefined)
  useEffect(() => {
    deniedAt.current = refusal
  }, [refusal])

  return { page, collectable, missing, candidates, quoteCurrencies, denied, deniedAt }
}
