import { ApiError, type HttpClient } from '@/shared/lib/http'

import type { AiConfiguration } from '../model/ai-configuration'
import { AdminReadFailure } from '../model/read-failure'
import type { ConsoleEntry } from '../model/system-consoles'
import { aiConfigurationOf, systemConsolesOf } from './dto'
import { adminEndpoints } from './endpoints'

export function fetchAiConfiguration(http: HttpClient, signal: AbortSignal): Promise<AiConfiguration> {
  return http.send(adminEndpoints.aiConfiguration, { signal, parse: aiConfigurationOf })
}

export function fetchSystemConsoles(http: HttpClient, signal: AbortSignal): Promise<ConsoleEntry[]> {
  return http.send(adminEndpoints.systemConsoles, { signal, parse: systemConsolesOf })
}

/** Refused (401/403) or anything else, including the sidecar being off and an unreadable answer. */
export function toAdminReadFailure(error: unknown): AdminReadFailure {
  const refused = error instanceof ApiError && (error.kind === 'unauthorized' || error.kind === 'forbidden')
  return new AdminReadFailure(refused ? 'forbidden' : 'unavailable')
}
