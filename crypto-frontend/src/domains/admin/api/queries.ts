import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchAiConfiguration, fetchSystemConsoles, toAdminReadFailure } from './admin-api'

const adminKeys = {
  all: ['admin'] as const,
  aiConfiguration: () => [...adminKeys.all, 'ai-configuration'] as const,
  systemConsoles: () => [...adminKeys.all, 'system-consoles'] as const,
}

/**
 * Read on demand: once when the panel opens and again when asked. A failed read is not retried, and
 * failures reach the panel as AdminReadFailure.
 */
const aiConfigurationQuery = (platform: Platform) =>
  queryOptions({
    queryKey: adminKeys.aiConfiguration(),
    queryFn: async ({ signal }) => {
      try {
        return await fetchAiConfiguration(clientOf(platform.transport), signal)
      } catch (error) {
        throw toAdminReadFailure(error)
      }
    },
    retry: false,
    staleTime: Number.POSITIVE_INFINITY,
    refetchOnWindowFocus: false,
  })

const systemConsolesQuery = (platform: Platform) =>
  queryOptions({
    queryKey: adminKeys.systemConsoles(),
    queryFn: async ({ signal }) => {
      try {
        return await fetchSystemConsoles(clientOf(platform.transport), signal)
      } catch (error) {
        throw toAdminReadFailure(error)
      }
    },
    retry: false,
    staleTime: Number.POSITIVE_INFINITY,
    refetchOnWindowFocus: false,
  })

export const adminQueries = { aiConfiguration: aiConfigurationQuery, systemConsoles: systemConsolesQuery }
