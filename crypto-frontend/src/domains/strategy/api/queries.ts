import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { StrategyDraft } from '../model/draft'
import { fetchStrategies, previewStrategy, removeStrategy, saveStrategy, toggleStrategy } from './strategy-api'

const strategyKeys = {
  all: ['strategies'] as const,
  list: () => [...strategyKeys.all, 'list'] as const,
}

/** Every strategy; read on entry, on request and after each write, never on a timer. */
const listQuery = (platform: Platform) =>
  queryOptions({
    queryKey: strategyKeys.list(),
    queryFn: ({ signal }) => fetchStrategies(clientOf(platform.transport), signal),
    retry: false,
  })

export const strategyQueries = { list: listQuery }

const saveMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ draft, stored }: { draft: StrategyDraft; stored: Readonly<Record<string, unknown>> }) =>
      saveStrategy(clientOf(platform.transport), draft, stored),
  })

const removeMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (id: number) => removeStrategy(clientOf(platform.transport), id) })

const toggleMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ id, enabled }: { id: number; enabled: boolean }) =>
      toggleStrategy(clientOf(platform.transport), id, enabled),
  })

/** The page's writes; it reads the list again after each, and switches a row optimistically. */
const previewMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: ({ draft, symbol, hours }: { draft: StrategyDraft; symbol: string; hours: number }) =>
      previewStrategy(clientOf(platform.transport), draft, symbol, hours),
  })

export const strategyMutations = {
  save: saveMutation,
  remove: removeMutation,
  toggle: toggleMutation,
  preview: previewMutation,
}
