import { Link } from '@tanstack/react-router'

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
      className="flex h-10 items-center gap-3 rounded-control px-3 text-text-2 transition-colors duration-150 ease-out hover:bg-ink-2 hover:text-text-1 aria-[current=page]:bg-brand/10 aria-[current=page]:font-semibold aria-[current=page]:text-brand"
    >
      {({ isActive }) => (
        <>
          <Icon size={20} weight={isActive ? 'duotone' : 'regular'} aria-hidden="true" className="shrink-0" />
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

/**
 * Every page the user may open, for the narrow-screen drawer. Groups are set apart by a hairline,
 * not a heading; each group still carries its name for assistive technology.
 */
export function NavigationLinks({ navigation, onNavigate }: NavigationLinksProps): React.JSX.Element {
  return (
    <div className="flex min-h-0 flex-1 flex-col divide-y divide-rule overflow-y-auto px-3">
      {[
        ...navigation.groups.map((group) => ({ id: group.id, label: group.label, entries: group.entries })),
        { id: 'footer', label: '账户与设置', entries: navigation.footer },
      ]
        .filter((group) => group.entries.length > 0)
        .map((group) => (
          <section key={group.id} aria-label={group.label} className="flex flex-col gap-0.5 py-3">
            {group.entries.map((entry) => (
              <NavigationLink key={entry.to} entry={entry} onNavigate={onNavigate} />
            ))}
          </section>
        ))}
    </div>
  )
}
