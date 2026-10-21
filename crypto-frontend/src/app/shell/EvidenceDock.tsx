import { XIcon } from '@phosphor-icons/react/dist/csr/X'
import { lazy, Suspense, useState, type KeyboardEvent, type PointerEvent, type ReactNode } from 'react'

import type { Conversation } from '@/pages/copilot'
import { clampDockWidth, DOCK_WIDTH } from '@/shared/lib/storage'
import { Dialog, IconButton } from '@/shared/ui'

// The conversation (its controls, Markdown and the stream reader) is a chunk of its own, fetched the
// first time the dock opens.
const ConversationPanel = lazy(() =>
  import('@/pages/copilot').then((module) => ({ default: module.ConversationPanel })),
)

/** Keyboard steps of the width handle. */
const STEP = 10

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
}

function DockBody({ conversation }: { conversation: Conversation | undefined }): React.JSX.Element {
  const loading = <p className="text-sm text-text-3">正在加载研判…</p>
  return (
    <div className="flex min-h-0 flex-1 flex-col px-4 pb-4">
      {conversation === undefined ? (
        loading
      ) : (
        <Suspense fallback={loading}>
          <ConversationPanel conversation={conversation} />
        </Suspense>
      )}
    </div>
  )
}

/** The drag and keyboard handle on the dock's left edge. */
function WidthHandle({ width, onWidth }: { width: number; onWidth: (width: number) => void }): React.JSX.Element {
  const [drag, setDrag] = useState<{ x: number; width: number } | undefined>(undefined)
  const onKeyDown = (event: KeyboardEvent<HTMLButtonElement>): void => {
    const change: Readonly<Record<string, number>> = {
      ArrowLeft: STEP,
      ArrowRight: -STEP,
      Home: DOCK_WIDTH.max - width,
      End: DOCK_WIDTH.min - width,
    }
    const by = change[event.key]
    if (by === undefined) return
    event.preventDefault()
    onWidth(clampDockWidth(width + by))
  }
  const onPointerDown = (event: PointerEvent<HTMLButtonElement>): void => {
    event.currentTarget.setPointerCapture(event.pointerId)
    setDrag({ x: event.clientX, width })
  }
  const onPointerMove = (event: PointerEvent<HTMLButtonElement>): void => {
    // The dock grows as the handle moves left.
    if (drag !== undefined) onWidth(clampDockWidth(drag.width + drag.x - event.clientX))
  }
  return (
    <button
      type="button"
      aria-label={`调整证据坞宽度，当前 ${String(width)} 像素；左右方向键调整`}
      onKeyDown={onKeyDown}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={() => {
        setDrag(undefined)
      }}
      className="absolute inset-y-0 -left-1 w-2 cursor-col-resize touch-none outline-none hover:bg-brand/30 focus-visible:bg-brand/50"
    />
  )
}

function Header({ onClose }: { onClose: () => void }): ReactNode {
  return (
    <div className="flex h-12 shrink-0 items-center gap-2 px-4">
      <h2 className="text-md font-semibold text-text-1">研判</h2>
      <IconButton label="收起证据坞" className="ml-auto" onClick={onClose}>
        <XIcon size={18} aria-hidden="true" />
      </IconButton>
    </div>
  )
}

/**
 * The evidence dock: the workspace's investigation, beside the page on wide screens (resizable, its
 * width kept as a preference) or over it on narrow ones. Closing it hides it; the conversation and a
 * turn in flight go on.
 */
export function EvidenceDock({
  open,
  onOpenChange,
  wide,
  width,
  onWidth,
  top,
  conversation,
}: EvidenceDockProps): React.JSX.Element | null {
  const close = (): void => {
    onOpenChange(false)
  }
  if (!wide) {
    return (
      <Dialog open={open} onOpenChange={onOpenChange} title="证据坞" hideTitle placement="right" width="panel">
        <Header onClose={close} />
        <DockBody conversation={conversation} />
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
      <WidthHandle width={width} onWidth={onWidth} />
      <Header onClose={close} />
      <DockBody conversation={conversation} />
    </aside>
  )
}
