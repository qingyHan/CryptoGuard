import { ClockCounterClockwiseIcon } from '@phosphor-icons/react/dist/csr/ClockCounterClockwise'
import { useEffect, useRef, useState } from 'react'

import { useLaunchCopilot } from '@/domains/cognition'
import { useMediaQuery } from '@/shared/lib/media'
import type { Platform } from '@/shared/lib/platform'
import { Button, Dialog, PageHeader } from '@/shared/ui'

import type { Conversation } from './conversation'
import { ConversationPanel } from './ConversationPanel'
import { SessionHistory } from './SessionHistory'

/** A subject in the address (`?context=ALERT&symbol=…&alertId=…`); the question itself never travels there. */
export interface CopilotAddress {
  context?: string | undefined
  symbol?: string | undefined
  alertId?: string | undefined
  at?: string | undefined
  evidence?: string | undefined
  from?: string | undefined
}

const hasSubject = (address: CopilotAddress): boolean => Object.values(address).some((value) => value !== undefined)

/** From this width the saved conversations sit beside the conversation instead of in a drawer. */
const WIDE = '(min-width: 1024px)'

export interface CopilotPageProps {
  platform: Platform
  /** The workspace's conversation; undefined while its chunk loads. */
  conversation: Conversation | undefined
  address: CopilotAddress
  /** Takes the subject out of the address once it was handed over, so it is handed over once. */
  onSubjectTaken: () => void
}

/**
 * The investigation page: the saved conversations beside the workspace's conversation (the same one the
 * evidence dock shows). On narrow screens the saved conversations open in a drawer.
 */
export function CopilotPage({ platform, conversation, address, onSubjectTaken }: CopilotPageProps): React.JSX.Element {
  const launch = useLaunchCopilot()
  const wide = useMediaQuery(WIDE)
  const [historyOpen, setHistoryOpen] = useState(false)
  // The subject last handed over: the address keeps it until the navigation that drops it lands, and
  // the effect runs again meanwhile (and twice under StrictMode). A ref because it records a side effect
  // already done, not something to render; the conversation cannot be the one to tell, since asking it
  // about the same subject again later is a new request.
  const handed = useRef<string | undefined>(undefined)
  useEffect(() => {
    const key = JSON.stringify(address)
    if (!hasSubject(address) || launch === undefined || conversation === undefined || handed.current === key) return
    handed.current = key
    launch({
      kind: address.context,
      symbol: address.symbol,
      alertId: address.alertId,
      at: address.at,
      evidenceNodeIds: address.evidence,
      sourceRoute: address.from,
    })
    onSubjectTaken()
  }, [launch, conversation, address, onSubjectTaken])

  return (
    // Exactly the screen below the one-row top bar (56px and its rule): the conversation ends at the foot.
    <div className="flex h-[calc(100dvh-3.5rem-1px)] min-h-[32rem] flex-col gap-4 px-4 py-5 lg:px-6">
      <PageHeader
        title="智能研判"
        actions={
          wide ? undefined : (
            <Button
              size="sm"
              variant="secondary"
              onClick={() => {
                setHistoryOpen(true)
              }}
            >
              <ClockCounterClockwiseIcon size={16} aria-hidden="true" />
              历史会话
            </Button>
          )
        }
      />
      {conversation === undefined ? (
        <p className="text-sm text-text-3">正在加载研判…</p>
      ) : (
        // Two panels on the page's ground: the history and the conversation each on its own surface.
        <div className="grid min-h-0 flex-1 gap-5 lg:grid-cols-[17rem_minmax(0,1fr)]">
          {wide ? (
            <div className="flex min-h-0 flex-col rounded-panel bg-ink-1 p-4 shadow-panel">
              <h2 className="mb-3 text-sm font-semibold text-text-1">历史会话</h2>
              <SessionHistory platform={platform} conversation={conversation} />
            </div>
          ) : (
            <Dialog open={historyOpen} onOpenChange={setHistoryOpen} title="历史会话" placement="left" width="rail">
              <div className="flex min-h-0 flex-1 flex-col p-4">
                <SessionHistory
                  platform={platform}
                  conversation={conversation}
                  onOpened={() => {
                    setHistoryOpen(false)
                  }}
                />
              </div>
            </Dialog>
          )}
          <section aria-label="研判对话" className="flex min-h-0 flex-col rounded-panel bg-ink-1 p-5 shadow-panel">
            <ConversationPanel conversation={conversation} />
          </section>
        </div>
      )}
    </div>
  )
}
