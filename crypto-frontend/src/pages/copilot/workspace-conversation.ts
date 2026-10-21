import type { QueryClient } from '@tanstack/react-query'

import { cognitionMutations } from '@/domains/cognition'
import type { Platform } from '@/shared/lib/platform'

import { createConversation, type Conversation } from './conversation'

/** The conversation of a workspace: each turn runs as the investigation mutation of `client`. */
export function workspaceConversation(client: QueryClient, platform: Platform): Conversation {
  return createConversation({
    ask: (turn) => client.getMutationCache().build(client, cognitionMutations.ask(platform)).execute(turn),
  })
}
