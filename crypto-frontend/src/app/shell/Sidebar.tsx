import { Link } from '@tanstack/react-router'
import type { ReactNode } from 'react'

import { BrandMark } from '@/shared/ui'

import type { Navigation, NavigationEntry } from './navigation'

function NavigationLink({
  entry,
  onNavigate,
}: {
  entry: NavigationEntry
  onNavigate?: (() => void) | undefined
}): React.JSX.Element {
  const { icon: Icon } = entry
  return (
    <Link
      to={entry.to}
      onClick={onNavigate}
      className="relative flex h-[34px] items-center gap-[11px] rounded-control px-2.5 text-text-2 transition-colors duration-150 ease-out hover:bg-ink-2 hover:text-text-1 aria-[current=page]:bg-ink-2 aria-[current=page]:font-medium aria-[current=page]:text-text-1 aria-[current=page]:before:absolute aria-[current=page]:before:inset-y-2 aria-[current=page]:before:-left-2.5 aria-[current=page]:before:w-[3px] aria-[current=page]:before:rounded-r-full aria-[current=page]:before:bg-brand"
    >
      {({ isActive }) => (
        <>
          <Icon size={18} weight={isActive ? 'fill' : 'regular'} aria-hidden="true" className="shrink-0" />
          <span className="truncate">{entry.label}</span>
        </>
      )}
    </Link>
  )
}

export interface NavigationLinksProps {
  navigation: Navigation
  /** Called after a link is followed, so the narrow-screen drawer can close. */
  onNavigate?: () => void
}

/** The task groups and the footer links, shared by the sidebar and the narrow-screen drawer. */
export function NavigationLinks({ navigation, onNavigate }: NavigationLinksProps): React.JSX.Element {
  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <div className="flex min-h-0 flex-1 flex-col gap-3.5 overflow-y-auto px-2.5 pt-2.5 pb-4">
        {navigation.groups.map((group) => (
          <section key={group.id} aria-label={group.label} className="flex flex-col gap-0.5">
            <div
              className="flex items-center gap-2 px-2.5 pb-1.5 text-2xs tracking-widest text-text-3"
              aria-hidden="true"
            >
              <span className="h-px w-2.5 bg-rule-strong" />
              {group.label}
            </div>
            {group.entries.map((entry) => (
              <NavigationLink key={entry.to} entry={entry} onNavigate={onNavigate} />
            ))}
          </section>
        ))}
      </div>
      {navigation.footer.length > 0 && (
        <div className="flex flex-col gap-0.5 border-t border-rule px-2.5 pt-2.5">
          {navigation.footer.map((entry) => (
            <NavigationLink key={entry.to} entry={entry} onNavigate={onNavigate} />
          ))}
        </div>
      )}
    </div>
  )
}

/** The product's name and mark at the top of the sidebar and the drawer; leads to the default workspace. */
export function BrandBlock(): React.JSX.Element {
  return (
    <Link to="/" className="flex h-15 shrink-0 items-center gap-2.5 border-b border-rule px-[18px]">
      <BrandMark />
      <span className="flex flex-col">
        <span className="text-md leading-none font-semibold tracking-wide text-text-1">CryptoGuard</span>
        <span className="text-2xs text-text-3">多源行情风控终端</span>
      </span>
    </Link>
  )
}

export interface SidebarProps {
  navigation: Navigation
  /** The signed-in user's card, which opens the account menu. */
  account: ReactNode
}

/** The named navigation down the left edge, from md up; narrower screens use the drawer instead. */
export function Sidebar({ navigation, account }: SidebarProps): React.JSX.Element {
  return (
    <aside className="sticky top-0 hidden h-dvh flex-col border-r border-rule bg-ink-0 md:flex">
      <BrandBlock />
      <nav aria-label="主导航" className="flex min-h-0 flex-1 flex-col">
        <NavigationLinks navigation={navigation} />
      </nav>
      <div className="p-2.5">{account}</div>
    </aside>
  )
}
