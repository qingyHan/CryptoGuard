import { createContext, use, useEffect, type ReactNode } from 'react'
import { createPortal } from 'react-dom'

/**
 * A page's subject in the side dock: its tab label. The page ends the topic by unmounting it (its own
 * close control); collapsing the dock or switching its tab only hides it — the topic stays mounted.
 */
export interface DockTopicEntry {
  label: string
}

/**
 * The side dock as a page sees it, provided by the frame around the pages: where a topic's content goes
 * (`slot`, kept for the life of the frame), and how to put a topic there.
 */
export interface DockHost {
  slot: HTMLElement | null
  /** Shows `topic` in the dock and opens it; the returned function takes the topic away again. */
  show: (topic: DockTopicEntry) => () => void
}

export const DockHostContext = createContext<DockHost | undefined>(undefined)

export interface DockTopicProps {
  label: string
  children: ReactNode
}

/**
 * Renders `children` in the side dock under the tab `label` while it is mounted, opening the dock on it.
 * The content stays the page's own (its state, its queries); outside a frame with a dock nothing shows.
 */
export function DockTopic({ label, children }: DockTopicProps): React.JSX.Element | null {
  const host = use(DockHostContext)
  const show = host?.show
  useEffect(() => show?.({ label }), [show, label])
  if (host?.slot === null || host === undefined) return null
  return createPortal(children, host.slot)
}
