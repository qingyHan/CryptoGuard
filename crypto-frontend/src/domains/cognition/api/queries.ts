import { mutationOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { ChatTurn } from '../model/turn'
import { askAgent } from './chat-api'

/**
 * One turn of the investigation. Never retried: once the server answered with a stream it may have
 * started the turn (the one safe retry, as JSON, happens inside `askAgent`).
 */
const askMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (turn: ChatTurn) => askAgent(clientOf(platform.transport), turn),
    retry: false,
  })

export const cognitionMutations = { ask: askMutation }
