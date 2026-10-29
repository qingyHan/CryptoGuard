import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { CandidateQuery, ConfiguredQuery } from '../model/address'
import type { SymbolDraft } from '../model/draft'
import type { ImportGroup } from '../model/import'
import type { SyncDraft } from '../model/sync'
import {
  createSymbol,
  fetchCandidates,
  fetchCollectableCount,
  fetchQuoteCurrencies,
  fetchSymbol,
  fetchSymbolPage,
  importSymbols,
  removeSymbol,
  removeSymbols,
  setCandidateStatus,
  syncCatalog,
  toggleSymbol,
  updateSymbol,
  validateSymbol,
} from './symbols-api'

const symbolKeys = {
  all: ['symbols'] as const,
  page: (query: ConfiguredQuery) => [...symbolKeys.all, 'page', query] as const,
  detail: (id: number) => [...symbolKeys.all, 'detail', id] as const,
  collectable: () => [...symbolKeys.all, 'collectable'] as const,
  candidates: (query: CandidateQuery) => [...symbolKeys.all, 'candidates', query] as const,
  quoteCurrencies: () => [...symbolKeys.all, 'quote-currencies'] as const,
}

/**
 * Reads of the configuration. None is polled: pairs change only by someone's hand, and every write
 * reads everything again. A new query shows nothing of the previous one's rows; failures are not retried.
 */
const pageQuery = (platform: Platform, query: ConfiguredQuery) =>
  queryOptions({
    queryKey: symbolKeys.page(query),
    queryFn: ({ signal }) => fetchSymbolPage(clientOf(platform.transport), query, signal),
    retry: false,
  })

/** One pair as stored now, read when it is opened for editing so another hand's change is not overwritten. */
const detailQuery = (platform: Platform, id: number) =>
  queryOptions({
    queryKey: symbolKeys.detail(id),
    queryFn: ({ signal }) => fetchSymbol(clientOf(platform.transport), id, signal),
    staleTime: 0,
    gcTime: 0,
    retry: false,
  })

const collectableQuery = (platform: Platform) =>
  queryOptions({
    queryKey: symbolKeys.collectable(),
    queryFn: ({ signal }) => fetchCollectableCount(clientOf(platform.transport), signal),
    retry: false,
  })

const candidatesQuery = (platform: Platform, query: CandidateQuery) =>
  queryOptions({
    queryKey: symbolKeys.candidates(query),
    queryFn: ({ signal }) => fetchCandidates(clientOf(platform.transport), query, signal),
    retry: false,
  })

const quoteCurrenciesQuery = (platform: Platform) =>
  queryOptions({
    queryKey: symbolKeys.quoteCurrencies(),
    queryFn: ({ signal }) => fetchQuoteCurrencies(clientOf(platform.transport), signal),
    retry: false,
  })

export const symbolQueries = {
  /** Every read of the page: each write reads them all again. */
  all: (): readonly ['symbols'] => symbolKeys.all,
  page: pageQuery,
  detail: detailQuery,
  collectable: collectableQuery,
  candidates: candidatesQuery,
  quoteCurrencies: quoteCurrenciesQuery,
}

const createMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (draft: SymbolDraft) => createSymbol(clientOf(platform.transport), draft) })

const updateMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ id, draft }: { id: number; draft: SymbolDraft }) =>
      updateSymbol(clientOf(platform.transport), id, draft),
  })

const removeMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (id: number) => removeSymbol(clientOf(platform.transport), id) })

const removeManyMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (ids: readonly number[]) => removeSymbols(clientOf(platform.transport), ids) })

const toggleMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ id, isActive }: { id: number; isActive: boolean }) =>
      toggleSymbol(clientOf(platform.transport), id, isActive),
  })

const candidateStatusMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ symbol, enabled }: { symbol: string; enabled: boolean }) =>
      setCandidateStatus(clientOf(platform.transport), symbol, enabled),
  })

const validateMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ symbol, quoteCurrency }: { symbol: string; quoteCurrency: string }) =>
      validateSymbol(clientOf(platform.transport), symbol, quoteCurrency),
  })

const importMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (groups: readonly ImportGroup[]) => importSymbols(clientOf(platform.transport), groups),
  })

const syncMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (draft: SyncDraft) => syncCatalog(clientOf(platform.transport), draft) })

export const symbolMutations = {
  create: createMutation,
  update: updateMutation,
  remove: removeMutation,
  removeMany: removeManyMutation,
  toggle: toggleMutation,
  candidateStatus: candidateStatusMutation,
  validate: validateMutation,
  importMany: importMutation,
  sync: syncMutation,
}
