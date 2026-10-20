import { CaretDownIcon } from '@phosphor-icons/react/dist/csr/CaretDown'
import { Link, useLocation } from '@tanstack/react-router'
import { useEffect, useId, useRef, useState } from 'react'

import type { NavigationGroup } from './navigation'

/**
 * One task group in the top bar: a button that opens a panel with the group's pages. The button reads
 * as current, in colour and in words, when the open page belongs to the group. Escape, a click
 * elsewhere, focus moving out or following a link closes the panel; Escape returns focus to the button.
 */
export function GroupMenu({ group }: { group: NavigationGroup }): React.JSX.Element {
  const [open, setOpen] = useState(false)
  const panelId = useId()
  const box = useRef<HTMLDivElement>(null)
  const button = useRef<HTMLButtonElement>(null)
  const pathname = useLocation({ select: (location) => location.pathname })
  const current = group.entries.some((entry) => pathname === entry.to || pathname.startsWith(`${entry.to}/`))

  useEffect(() => {
    if (!open) return undefined
    const closeOutside = (event: PointerEvent): void => {
      if (event.target instanceof Node && box.current?.contains(event.target) !== true) setOpen(false)
    }
    const closeOnEscape = (event: KeyboardEvent): void => {
      if (event.key !== 'Escape') return
      setOpen(false)
      button.current?.focus()
    }
    document.addEventListener('pointerdown', closeOutside)
    document.addEventListener('keydown', closeOnEscape)
    return () => {
      document.removeEventListener('pointerdown', closeOutside)
      document.removeEventListener('keydown', closeOnEscape)
    }
  }, [open])

  return (
    <div
      ref={box}
      className="relative"
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) setOpen(false)
      }}
    >
      <button
        ref={button}
        type="button"
        aria-expanded={open}
        aria-controls={panelId}
        onClick={() => {
          setOpen((value) => !value)
        }}
        className={`flex h-9 items-center gap-1.5 rounded-control px-3 text-sm font-semibold transition-colors duration-150 ease-out hover:bg-ink-2 ${current ? 'text-brand' : 'text-text-2 hover:text-text-1'}`}
      >
        {group.label}
        {current && <span className="sr-only">（当前所在）</span>}
        <CaretDownIcon
          size={12}
          aria-hidden="true"
          className={`transition-transform duration-150 ${open ? 'rotate-180' : ''}`}
        />
      </button>
      <div
        id={panelId}
        hidden={!open}
        className="absolute top-full left-0 z-30 mt-2 w-80 rounded-overlay bg-ink-1 p-2 shadow-overlay"
      >
        <ul aria-label={group.label} className="flex flex-col gap-0.5">
          {group.entries.map(({ to, label, icon: Icon }) => (
            <li key={to}>
              <Link
                to={to}
                onClick={() => {
                  setOpen(false)
                }}
                className="flex items-center gap-3 rounded-control px-2.5 py-2 text-sm text-text-1 transition-colors duration-150 ease-out hover:bg-ink-2 aria-[current=page]:bg-brand/10 aria-[current=page]:text-brand"
              >
                <span className="grid size-8 shrink-0 place-items-center rounded-control bg-ink-2 text-brand">
                  <Icon size={18} weight="duotone" aria-hidden="true" />
                </span>
                <span className="font-medium">{label}</span>
              </Link>
            </li>
          ))}
        </ul>
      </div>
    </div>
  )
}
