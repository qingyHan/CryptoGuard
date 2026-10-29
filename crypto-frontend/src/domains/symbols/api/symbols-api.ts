import { isRecord } from '@/shared/lib/fields'
import type { HttpClient } from '@/shared/lib/http'

import { candidateParams, configuredParams, type CandidateQuery, type ConfiguredQuery } from '../model/address'
import {
  candidatesFrom,
  candidateStatusFrom,
  quoteCurrenciesFrom,
  type Candidate,
  type QuoteCurrency,
} from '../model/candidate'
import {
  collectableCountFrom,
  symbolConfigFrom,
  symbolPageFrom,
  type SymbolConfig,
  type SymbolPage,
} from '../model/config'
import { draftBody, type SymbolDraft } from '../model/draft'
import { importBody, importOutcomeFrom, joinOutcomes, type ImportGroup, type ImportOutcome } from '../model/import'
import { syncBody, syncOutcomeFrom, type SyncDraft, type SyncOutcome } from '../model/sync'
import { symbolEndpoints } from './endpoints'

/** A write the backend answers with a message only: the message is for its logs, the page says its own. */
const done = (): undefined => undefined

export function fetchSymbolPage(http: HttpClient, query: ConfiguredQuery, signal: AbortSignal): Promise<SymbolPage> {
  return http.send(symbolEndpoints.page, { signal, query: configuredParams(query), parse: symbolPageFrom })
}

export function fetchSymbol(http: HttpClient, id: number, signal: AbortSignal): Promise<SymbolConfig> {
  return http.send(symbolEndpoints.detail, {
    signal,
    params: { id },
    parse: (data) => {
      const config = isRecord(data) ? symbolConfigFrom(data) : undefined
      if (config === undefined) throw new TypeError('The pair is not a configured pair.')
      return config
    },
  })
}

export function fetchCollectableCount(http: HttpClient, signal: AbortSignal): Promise<number> {
  return http.send(symbolEndpoints.collectable, { signal, parse: collectableCountFrom })
}

export function fetchCandidates(http: HttpClient, query: CandidateQuery, signal: AbortSignal): Promise<Candidate[]> {
  return http.send(symbolEndpoints.candidates, { signal, query: candidateParams(query), parse: candidatesFrom })
}

export function fetchQuoteCurrencies(http: HttpClient, signal: AbortSignal): Promise<QuoteCurrency[]> {
  return http.send(symbolEndpoints.quoteCurrencies, {
    signal,
    query: { enabledOnly: 'false' },
    parse: quoteCurrenciesFrom,
  })
}

export function createSymbol(http: HttpClient, draft: SymbolDraft): Promise<undefined> {
  return http.send(symbolEndpoints.create, { body: draftBody(draft), parse: done })
}

export function updateSymbol(http: HttpClient, id: number, draft: SymbolDraft): Promise<undefined> {
  return http.send(symbolEndpoints.update, { params: { id }, body: draftBody(draft), parse: done })
}

export function removeSymbol(http: HttpClient, id: number): Promise<undefined> {
  return http.send(symbolEndpoints.remove, { params: { id }, parse: done })
}

export function removeSymbols(http: HttpClient, ids: readonly number[]): Promise<undefined> {
  return http.send(symbolEndpoints.removeMany, { body: ids, parse: done })
}

export function toggleSymbol(http: HttpClient, id: number, isActive: boolean): Promise<undefined> {
  return http.send(symbolEndpoints.toggle, { params: { id }, query: { isActive }, parse: done })
}

export function setCandidateStatus(http: HttpClient, symbol: string, enabled: boolean): Promise<boolean> {
  return http.send(symbolEndpoints.candidateStatus, {
    params: { symbol },
    query: { enabled },
    parse: candidateStatusFrom,
  })
}

/** Checks one pair against the mapping centre: resolves when it is valid, fails with the reason when not. */
export function validateSymbol(http: HttpClient, symbol: string, quoteCurrency: string): Promise<undefined> {
  return http.send(symbolEndpoints.validate, { body: { symbol, quoteCurrency }, parse: done })
}

/** Imports every group, one request per quote currency (the backend checks each request against one), the answers joined. */
export async function importSymbols(http: HttpClient, groups: readonly ImportGroup[]): Promise<ImportOutcome> {
  const outcomes = await Promise.all(
    groups.map((group) => http.send(symbolEndpoints.importMany, { body: importBody(group), parse: importOutcomeFrom })),
  )
  return joinOutcomes(outcomes)
}

export function syncCatalog(http: HttpClient, draft: SyncDraft): Promise<SyncOutcome> {
  return http.send(symbolEndpoints.sync, { body: syncBody(draft), timeoutMs: 120_000, parse: syncOutcomeFrom })
}
