import { createContext, use, useEffect } from 'react'

import type { Conversation } from '@/pages/copilot'

/** The workspace's conversation as the shell holds it: undefined until its chunk loaded. */
interface ConversationHost {
  conversation: Conversation | undefined
  /** Creates the conversation if it does not exist yet. */
  ensure: () => void
}

export const ConversationHostContext = createContext<ConversationHost | undefined>(undefined)

/**
 * The workspace's conversation, for the investigation page: the same one the evidence dock shows, so a
 * turn started in either place goes on in the other. Asking for it creates it.
 */
export function useWorkspaceConversation(): Conversation | undefined {
  const host = use(ConversationHostContext)
  const ensure = host?.ensure
  useEffect(() => {
    ensure?.()
  }, [ensure])
  return host?.conversation
}
