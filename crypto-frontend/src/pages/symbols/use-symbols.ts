import { useQuery, type UseQueryResult } from '@tanstack/react-query'
import type { RefObject } from 'react'

import {
  symbolQueries,
  type Candidate,
  type CandidateQuery,
  type ConfiguredQuery,
  type QuoteCurrency,
  type SymbolPage,
  type SymbolView,
} from '@/domains/symbols'
import { usePageRefusal } from '@/shared/lib/errors'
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
  /** Marks the start of the reader's check, as the reads are asked again. */
  check: () => void
}

/**
 * The page's reads. The configured pairs and the funnel's counts are read for both views; candidates
 * and quote currencies only while the candidates are shown. A refusal of any of them refuses the whole
 * page — every pair-configuration endpoint has the same rule. Only a check the reader starts after
 * it lifts the refusal, once the configured pairs are read in it and nothing in it is refused again.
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

  const { denied, deniedAt, check } = usePageRefusal([page, collectable, missing, candidates, quoteCurrencies], [page])

  return { page, collectable, missing, candidates, quoteCurrencies, denied, deniedAt, check }
}
