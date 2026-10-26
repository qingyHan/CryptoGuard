import { XIcon } from '@phosphor-icons/react/dist/csr/X'
import { lazy, Suspense, type ReactNode } from 'react'

import type { Conversation } from '@/pages/copilot'
import { clampDockWidth, DOCK_WIDTH } from '@/shared/lib/storage'
import { Dialog, IconButton, ResizeHandle } from '@/shared/ui'

// The conversation (its controls, Markdown and the stream reader) is a chunk of its own, fetched the
// first time the dock opens.
const ConversationPanel = lazy(() =>
  import('@/pages/copilot').then((module) => ({ default: module.ConversationPanel })),
)

export interface EvidenceDockProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  /** Beside the page on wide screens; over it, as a modal panel, on narrow ones. */
  wide: boolean
  width: number
  onWidth: (width: number) => void
  /** Where the page begins under the sticky top bar, in pixels: the dock stays below it. */
  top: number
  /** Undefined while its chunk loads. */
  conversation: Conversation | undefined
  /** The label of the page's topic, when a page put one in the dock. */
  pageLabel: string | undefined
  tab: DockTab
  onTab: (tab: DockTab) => void
  /** The element the page's topic renders into; the dock takes it in while it shows the topic. */
  topicElement: HTMLElement
  /** The conversation is on screen as the page itself (the investigation page): the dock keeps only the page's topic. */
  conversationElsewhere: boolean
  /** Opens the conversation on the investigation page. */
  onOpenPage: () => void
}

function DockBody({
  conversation,
  onOpenPage,
}: {
  conversation: Conversation | undefined
  onOpenPage: () => void
}): React.JSX.Element {
  const loading = <p className="text-sm text-text-3">正在加载研判…</p>
  return (
    <div className="flex min-h-0 flex-1 flex-col px-4 pb-4">
      {conversation === undefined ? (
        loading
      ) : (
        <Suspense fallback={loading}>
          <ConversationPanel conversation={conversation} onOpenPage={onOpenPage} />
        </Suspense>
      )}
    </div>
  )
}

/** What the dock shows: the investigation, or the page's own topic (an alert's detail, say). */
export type DockTab = 'copilot' | 'page'

const TAB_LOOK =
  'border-b-2 border-transparent py-3 text-sm text-text-2 transition-colors duration-150 ease-out hover:text-text-1 aria-pressed:border-brand aria-pressed:font-medium aria-pressed:text-text-1'

interface HeaderProps {
  onClose: () => void
  /** The page topic's tab label, when a page put one in the dock. */
  pageLabel: string | undefined
  tab: DockTab
  onTab: (tab: DockTab) => void
  /** Only the page's topic is offered (see `conversationElsewhere`). */
  pageOnly: boolean
}

function Header({ onClose, pageLabel, tab, onTab, pageOnly }: HeaderProps): ReactNode {
  return (
    <div className="flex h-12 shrink-0 items-center gap-2 border-b border-rule px-4">
      {pageLabel === undefined || pageOnly ? (
        <h2 className="text-md font-semibold text-text-1">{pageLabel ?? '研判'}</h2>
      ) : (
        // Two views of the dock, switched like a segmented control; the shell carries no tab library.
        <fieldset aria-label="证据坞内容" className="m-0 flex gap-5 border-0 p-0">
          {(['page', 'copilot'] as const).map((value) => (
            <button
              key={value}
              type="button"
              aria-pressed={tab === value}
              onClick={() => {
                onTab(value)
              }}
              className={TAB_LOOK}
            >
              {value === 'page' ? pageLabel : '研判'}
            </button>
          ))}
        </fieldset>
      )}
      <IconButton label="收起证据坞" className="ml-auto" onClick={onClose}>
        <XIcon size={18} aria-hidden="true" />
      </IconButton>
    </div>
  )
}

/**
 * The evidence dock: the workspace's investigation and the page's own topic, beside the page on wide
 * screens (resizable, its width kept as a preference) or over it on narrow ones. Closing it hides it;
 * the conversation and a turn in flight go on.
 */
export function EvidenceDock({
  open,
  onOpenChange,
  wide,
  width,
  onWidth,
  top,
  conversation,
  pageLabel,
  tab,
  onTab,
  topicElement,
  conversationElsewhere,
  onOpenPage,
}: EvidenceDockProps): React.JSX.Element | null {
  const close = (): void => {
    onOpenChange(false)
  }
  const showingPage = pageLabel !== undefined && (tab === 'page' || conversationElsewhere)
  const header = (
    <Header
      onClose={close}
      pageLabel={pageLabel}
      tab={showingPage ? 'page' : 'copilot'}
      onTab={onTab}
      pageOnly={conversationElsewhere}
    />
  )
  const body = showingPage ? (
    <div
      ref={(holder) => {
        holder?.append(topicElement)
      }}
      className="flex min-h-0 flex-1 flex-col overflow-y-auto px-4 py-4"
    />
  ) : (
    <DockBody conversation={conversation} onOpenPage={onOpenPage} />
  )
  if (!wide) {
    return (
      <Dialog open={open} onOpenChange={onOpenChange} title="证据坞" hideTitle placement="right" width="panel">
        {header}
        {body}
      </Dialog>
    )
  }
  if (!open) return null
  return (
    <aside
      aria-label="证据坞"
      style={{ width: `${String(width)}px`, top: `${String(top)}px`, height: `calc(100dvh - ${String(top)}px)` }}
      className="sticky flex shrink-0 flex-col border-l border-rule bg-ink-1"
    >
      <ResizeHandle
        label="调整证据坞宽度"
        value={width}
        min={DOCK_WIDTH.min}
        max={DOCK_WIDTH.max}
        step={10}
        grows="left"
        onChange={(next) => {
          onWidth(clampDockWidth(next))
        }}
        className="absolute inset-y-0 -left-1"
      />
      {header}
      {body}
    </aside>
  )
}
