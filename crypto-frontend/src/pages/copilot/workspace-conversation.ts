import type { MutationOptions, QueryClient } from '@tanstack/react-query'

import { cognitionMutations, cognitionQueries } from '@/domains/cognition'
import { sessionQueries } from '@/domains/session'
import type { Platform } from '@/shared/lib/platform'
import { readDraft, saveDraft } from '@/shared/lib/storage'

import { createConversation, type Conversation } from './conversation'

/**
 * The conversation of a workspace: each turn and command runs as a mutation of `client`, saved
 * conversations are read through its queries, and the draft is kept for the signed-in account.
 */
export function workspaceConversation(client: QueryClient, platform: Platform): Conversation {
  const mutate =
    <Output, Input>(options: MutationOptions<Output, Error, Input>) =>
    (input: Input): Promise<Output> =>
      client.getMutationCache().build(client, options).execute(input)
  const userId = (): number | undefined => client.getQueryData(sessionQueries.me(platform).queryKey)?.userId
  return createConversation({
    ask: mutate(cognitionMutations.ask(platform)),
    history: (sessionId) => client.query(cognitionQueries.messages(platform, sessionId)),
    compileRule: mutate(cognitionMutations.compileRule(platform)),
    tryRule: mutate(cognitionMutations.tryRule(platform)),
    replay: mutate(cognitionMutations.replay(platform)),
    deleteSession: mutate(cognitionMutations.deleteSession(platform)),
    record: (event) => {
      void mutate(cognitionMutations.kpiEvent(platform))(event)
    },
    sessionsChanged: () => {
      void client.invalidateQueries({ queryKey: cognitionQueries.sessionsKey() })
    },
    drafts: {
      read: () => readDraft(userId()),
      write: (text) => {
        saveDraft(userId(), text)
      },
    },
  })
}
