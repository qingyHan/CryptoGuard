import { PushPinSimpleIcon } from '@phosphor-icons/react/dist/csr/PushPinSimple'
import { PushPinSimpleSlashIcon } from '@phosphor-icons/react/dist/csr/PushPinSimpleSlash'
import { Link } from '@tanstack/react-router'

import { cn } from '@/shared/lib/cn'
import { BrandMark, IconButton } from '@/shared/ui'

import type { Navigation, NavigationEntry } from './navigation'

/**
 * Text that belongs to the expanded rail. It stays in the accessibility tree while collapsed (the
 * links keep their names); it is only clipped and faded out.
 */
const EXPANDED_ONLY =
  'whitespace-nowrap opacity-0 transition-opacity duration-150 group-hover/rail:opacity-100 group-focus-within/rail:opacity-100 group-data-pinned/rail:opacity-100'

interface NavigationLinkProps {
  entry: NavigationEntry
  /** Inside the rail labels fade in with it; in the drawer they always show. */
  inRail: boolean
  onNavigate?: (() => void) | undefined
}

function NavigationLink({ entry, inRail, onNavigate }: NavigationLinkProps): React.JSX.Element {
  const { icon: Icon } = entry
  return (
    <Link
      to={entry.to}
      onClick={onNavigate}
      className="relative flex h-10 items-center gap-3 rounded-control px-[18px] text-text-2 outline-offset-[-2px] transition-colors duration-150 ease-out hover:bg-ink-2 hover:text-text-1 aria-[current=page]:bg-ink-2 aria-[current=page]:text-text-1 aria-[current=page]:before:absolute aria-[current=page]:before:inset-y-2 aria-[current=page]:before:left-0 aria-[current=page]:before:w-0.5 aria-[current=page]:before:rounded-full aria-[current=page]:before:bg-brand"
    >
      {({ isActive }) => (
        <>
          <Icon size={20} weight={isActive ? 'fill' : 'regular'} aria-hidden="true" className="shrink-0" />
          <span className={cn('text-sm', inRail && EXPANDED_ONLY)}>{entry.label}</span>
        </>
      )}
    </Link>
  )
}

export interface NavigationLinksProps {
  navigation: Navigation
  inRail: boolean
  onNavigate?: () => void
}

/** The grouped links, shared by the rail and the narrow-screen drawer. */
export function NavigationLinks({ navigation, inRail, onNavigate }: NavigationLinksProps): React.JSX.Element {
  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <div className="flex min-h-0 flex-1 flex-col gap-1 overflow-y-auto px-1.5 py-2">
        {navigation.groups.map((group) => (
          <section key={group.id} aria-label={group.label} className="flex flex-col gap-0.5">
            {/* A short tick separates groups on the collapsed rail; the name appears when expanded. */}
            <div className="flex h-7 items-center gap-2 px-[18px]" aria-hidden="true">
              <span className="h-px w-3 shrink-0 bg-rule-strong" />
              <span className={cn('text-2xs font-medium text-text-3', inRail && EXPANDED_ONLY)}>{group.label}</span>
            </div>
            {group.entries.map((entry) => (
              <NavigationLink key={entry.to} entry={entry} inRail={inRail} onNavigate={onNavigate} />
            ))}
          </section>
        ))}
      </div>
      {navigation.footer.length > 0 && (
        <div className="flex flex-col gap-0.5 border-t border-rule px-1.5 py-2">
          {navigation.footer.map((entry) => (
            <NavigationLink key={entry.to} entry={entry} inRail={inRail} onNavigate={onNavigate} />
          ))}
        </div>
      )}
    </div>
  )
}

export interface NavigationRailProps {
  navigation: Navigation
  pinned: boolean
  onPinnedChange: (pinned: boolean) => void
}

/**
 * The 56px icon rail. Hovering or focusing it unfolds it to 232px over the page; pinned, it stays
 * unfolded and the page makes room for it.
 */
export function NavigationRail({ navigation, pinned, onPinnedChange }: NavigationRailProps): React.JSX.Element {
  return (
    <div className={cn('hidden shrink-0 transition-[width] duration-200 ease-out md:block', pinned ? 'w-58' : 'w-14')}>
      <nav
        aria-label="主导航"
        data-pinned={pinned ? '' : undefined}
        className="group/rail fixed inset-y-0 left-0 z-30 flex w-14 flex-col overflow-hidden border-r border-rule bg-ink-0 transition-[width,box-shadow] duration-200 ease-out focus-within:w-58 focus-within:shadow-overlay hover:w-58 hover:shadow-overlay data-pinned:w-58 data-pinned:shadow-none"
      >
        <Link
          to="/"
          aria-label="CryptoGuard 首页"
          className="flex h-12 shrink-0 items-center gap-3 border-b border-rule px-[14px] outline-offset-[-2px]"
        >
          <BrandMark />
          <span className={cn('text-sm font-semibold text-text-1', EXPANDED_ONLY)}>CryptoGuard</span>
        </Link>
        <NavigationLinks navigation={navigation} inRail />
        <div className="flex h-11 shrink-0 items-center justify-end border-t border-rule px-2.5">
          <IconButton
            size="sm"
            label="固定导航"
            aria-pressed={pinned}
            onClick={() => {
              onPinnedChange(!pinned)
            }}
          >
            {pinned ? (
              <PushPinSimpleSlashIcon size={16} aria-hidden="true" />
            ) : (
              <PushPinSimpleIcon size={16} aria-hidden="true" />
            )}
          </IconButton>
        </div>
      </nav>
    </div>
  )
}
