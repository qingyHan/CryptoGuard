import { SidebarSimpleIcon } from '@phosphor-icons/react/dist/csr/SidebarSimple'
import { Link, useLocation } from '@tanstack/react-router'
import { useEffect, useRef, useState } from 'react'

import { clampSidebarWidth, SIDEBAR_WIDTH } from '@/shared/lib/storage'
import { BrandMark, Kbd, ModifierKbd, ResizeHandle } from '@/shared/ui'

import type { Navigation, NavigationEntry } from './navigation'

/** A drag that ends this far inside the narrowest width folds the sidebar to its rail. */
const FOLD_PAST = 56

/** A page the folded rail names beside its icon, and where. */
interface Hint {
  label: string
  /** The middle of the icon, from the top of the viewport. */
  y: number
  /** The rail's right edge. */
  x: number
}

const isCurrent = (pathname: string, entry: NavigationEntry): boolean =>
  pathname === entry.to || pathname.startsWith(`${entry.to}/`)

interface PageLinkProps {
  entry: NavigationEntry
  folded: boolean
  onNavigate?: (() => void) | undefined
  onHint?: ((hint: Hint | undefined) => void) | undefined
}

function PageLink({ entry, folded, onNavigate, onHint }: PageLinkProps): React.JSX.Element {
  const { icon: Icon } = entry
  const hint = (element: HTMLElement): void => {
    if (!folded || onHint === undefined) return
    const box = element.getBoundingClientRect()
    onHint({ label: entry.label, y: box.top + box.height / 2, x: box.right })
  }
  return (
    <Link
      to={entry.to}
      onClick={onNavigate}
      onPointerEnter={(event) => {
        hint(event.currentTarget)
      }}
      onPointerLeave={() => onHint?.(undefined)}
      onFocus={(event) => {
        hint(event.currentTarget)
      }}
      onBlur={() => onHint?.(undefined)}
      className={`relative flex h-10 items-center rounded-control text-sm text-text-2 transition-colors duration-150 ease-out hover:bg-ink-2 hover:text-text-1 aria-[current=page]:bg-ink-2 aria-[current=page]:font-semibold aria-[current=page]:text-text-1 ${folded ? 'justify-center' : 'gap-3 px-3'}`}
    >
      {({ isActive }) => (
        <>
          {/* The current page is marked by a bar on the edge as well as by colour. */}
          <span
            aria-hidden="true"
            className={`absolute top-2 bottom-2 -left-3 w-[3px] rounded-r-full bg-brand transition-opacity duration-150 ${isActive ? 'opacity-100' : 'opacity-0'}`}
          />
          <Icon
            size={20}
            weight={isActive ? 'duotone' : 'regular'}
            aria-hidden="true"
            className={`shrink-0 ${isActive ? 'text-brand' : ''}`}
          />
          <span className={folded ? 'sr-only' : 'truncate'}>{entry.label}</span>
        </>
      )}
    </Link>
  )
}

export interface SidebarNavProps {
  navigation: Navigation
  /** The icon rail: names are read out and shown beside an icon on hover or focus, not written. */
  folded: boolean
  /** Called after a link is followed, so the narrow-screen drawer can close. */
  onNavigate?: () => void
  onHint?: (hint: Hint | undefined) => void
  /** Settings too, as a group of its own (the drawer has no sidebar footer). */
  withFooter?: boolean
}

/**
 * Every page the user may open, in the four task groups of a shift. A group's heading says in words
 * when the open page is one of its own; on the rail the headings become hairlines and stay readable to
 * assistive technology.
 */
export function SidebarNav({
  navigation,
  folded,
  onNavigate,
  onHint,
  withFooter = false,
}: SidebarNavProps): React.JSX.Element {
  const pathname = useLocation({ select: (location) => location.pathname })
  const groups = [
    ...navigation.groups,
    ...(withFooter && navigation.footer.length > 0
      ? [{ id: 'footer', label: '账户与设置', entries: navigation.footer }]
      : []),
  ]
  return (
    <div className="flex flex-col gap-4 px-3 py-3">
      {groups.map((group) => {
        const current = group.entries.some((entry) => isCurrent(pathname, entry))
        return (
          <section key={group.id} aria-labelledby={`nav-group-${group.id}`} className="flex flex-col gap-0.5">
            <h2
              id={`nav-group-${group.id}`}
              className={
                folded
                  ? 'sr-only'
                  : `mb-1 px-3 text-2xs font-semibold tracking-wide ${current ? 'text-brand' : 'text-text-3'}`
              }
            >
              {group.label}
              {current && <span className="sr-only">（当前所在）</span>}
            </h2>
            {folded && <span aria-hidden="true" className="mx-auto mb-1 h-px w-6 bg-rule" />}
            <ul className="flex flex-col gap-0.5">
              {group.entries.map((entry) => (
                <li key={entry.to}>
                  <PageLink entry={entry} folded={folded} onNavigate={onNavigate} onHint={onHint} />
                </li>
              ))}
            </ul>
          </section>
        )
      })}
    </div>
  )
}

export interface SidebarProps {
  navigation: Navigation
  /** Folded to its icon rail. */
  folded: boolean
  onFold: (folded: boolean) => void
  /** The open width, in pixels. */
  width: number
  onWidth: (width: number) => void
}

/**
 * The navigation sidebar of wide screens: the product, the task groups, settings and the fold control.
 * Open, it is as wide as the reader dragged it (the edge is a slider, also from the keyboard); folded,
 * it is an icon rail whose names appear beside the icons. Dragging the edge well past its narrowest
 * width folds it; Ctrl/⌘ B folds and unfolds it from anywhere.
 */
export function Sidebar({ navigation, folded, onFold, width, onWidth }: SidebarProps): React.JSX.Element {
  const [hint, setHint] = useState<Hint | undefined>(undefined)
  // Width follows the pointer at once while dragging; folding and unfolding glide.
  const [dragging, setDragging] = useState(false)
  // A drag past the fold point shows the rail at once; letting go there keeps it, and the width the
  // drag started from is kept for the next unfold (the drag went through the narrowest width first).
  const [foldingDrag, setFoldingDrag] = useState(false)
  const [dragFrom, setDragFrom] = useState(width)
  const rail = folded || foldingDrag
  const shown = rail ? SIDEBAR_WIDTH.rail : width
  const fold = (next: boolean): void => {
    setHint(undefined)
    onFold(next)
  }
  // On the rail the toggle is an icon too, named beside it like the pages.
  const hintToggle = (element: HTMLElement): void => {
    if (!folded) return
    const box = element.getBoundingClientRect()
    setHint({ label: '展开侧栏', y: box.top + box.height / 2, x: box.right })
  }

  // Folding removes the width handle. If it had the keyboard focus (Ctrl/⌘ B pressed on it, or a drag
  // past the fold point), the focus goes to the toggle rather than back to the top of the page.
  const toggle = useRef<HTMLButtonElement>(null)
  const handleFocused = useRef(false)
  useEffect(() => {
    if (!folded || !handleFocused.current) return
    handleFocused.current = false
    if (document.activeElement === null || document.activeElement === document.body) toggle.current?.focus()
  }, [folded])

  return (
    <aside
      aria-label="侧栏"
      style={{ width: `${String(shown)}px` }}
      className={`sticky top-0 z-30 hidden h-dvh shrink-0 flex-col border-r border-rule bg-ink-1 lg:flex ${dragging ? '' : 'transition-[width] duration-200 ease-out motion-reduce:transition-none'}`}
    >
      <div className={`flex h-14 shrink-0 items-center ${rail ? 'justify-center' : 'px-5'}`}>
        <Link to="/" className="flex min-w-0 items-center gap-2.5 rounded-control">
          <BrandMark size="sm" />
          <span className={rail ? 'sr-only' : 'truncate text-md font-bold tracking-tight text-text-1'}>
            Crypto<span className="text-brand">Guard</span>
          </span>
        </Link>
      </div>
      {/* A hint is placed once, beside its icon: scrolling the icons away takes it down. */}
      <nav
        aria-label="主导航"
        onScroll={() => {
          setHint(undefined)
        }}
        className="min-h-0 flex-1 overflow-x-hidden overflow-y-auto"
      >
        <SidebarNav navigation={navigation} folded={rail} onHint={setHint} />
      </nav>
      <div className="flex shrink-0 flex-col gap-0.5 border-t border-rule px-3 py-3">
        {navigation.footer.map((entry) => (
          <PageLink key={entry.to} entry={entry} folded={rail} onHint={setHint} />
        ))}
        <button
          ref={toggle}
          type="button"
          aria-expanded={!folded}
          aria-keyshortcuts="Control+B Meta+B"
          onClick={() => {
            fold(!folded)
          }}
          onPointerEnter={(event) => {
            hintToggle(event.currentTarget)
          }}
          onPointerLeave={() => {
            setHint(undefined)
          }}
          onFocus={(event) => {
            hintToggle(event.currentTarget)
          }}
          onBlur={() => {
            setHint(undefined)
          }}
          className={`flex h-10 items-center rounded-control text-sm text-text-2 transition-colors duration-150 ease-out hover:bg-ink-2 hover:text-text-1 ${rail ? 'justify-center' : 'gap-3 px-3'}`}
        >
          <SidebarSimpleIcon
            size={20}
            aria-hidden="true"
            className={`shrink-0 transition-transform duration-200 motion-reduce:transition-none ${folded ? 'rotate-180' : ''}`}
          />
          <span className={rail ? 'sr-only' : ''}>{folded ? '展开侧栏' : '收起侧栏'}</span>
          {!rail && (
            <span aria-hidden="true" className="ml-auto flex items-center gap-0.5">
              <ModifierKbd />
              <Kbd>B</Kbd>
            </span>
          )}
        </button>
      </div>
      {!folded && (
        <ResizeHandle
          label="调整侧栏宽度"
          value={width}
          min={SIDEBAR_WIDTH.min}
          max={SIDEBAR_WIDTH.max}
          grows="right"
          onDragStart={() => {
            setDragging(true)
            setDragFrom(width)
          }}
          onChange={(next) => {
            // Past the fold point the open width is kept for the next unfold.
            const folding = next < SIDEBAR_WIDTH.min - FOLD_PAST
            setFoldingDrag(folding)
            if (!folding) onWidth(clampSidebarWidth(next))
          }}
          onRelease={(released) => {
            setDragging(false)
            setFoldingDrag(false)
            if (released >= SIDEBAR_WIDTH.min - FOLD_PAST) return
            onWidth(dragFrom)
            fold(true)
          }}
          onFocus={() => {
            handleFocused.current = true
          }}
          // Losing the focus to another element; a handle removed while focused has no successor.
          onBlur={(event) => {
            if (event.relatedTarget !== null) handleFocused.current = false
          }}
          className="absolute inset-y-0 -right-1"
        />
      )}
      {folded && hint !== undefined && (
        <span
          aria-hidden="true"
          style={{ top: `${String(hint.y)}px`, left: `${String(hint.x + 8)}px` }}
          className="pointer-events-none fixed z-50 -translate-y-1/2 rounded-control bg-text-1 px-2 py-1 text-xs font-medium whitespace-nowrap text-ink-1 shadow-overlay"
        >
          {hint.label}
        </span>
      )}
    </aside>
  )
}
