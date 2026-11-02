import { CaretDownIcon } from '@phosphor-icons/react/dist/csr/CaretDown'
import type { UseQueryResult } from '@tanstack/react-query'

import { roleLabel, type UserProfile } from '@/domains/session'
import { Avatar, MENU_TRIGGER_LOOK } from '@/shared/ui'

/**
 * The signed-in user as the top bar shows them: avatar, and from xl up the name with username and
 * roles. Never a guessed name while the profile is unknown. The trigger's accessible name is "账户："
 * and the name, at every width.
 */
export function AccountTriggerContent({ profile }: { profile: UseQueryResult<UserProfile> }): React.JSX.Element {
  const user = profile.data
  return (
    <>
      {user === undefined ? (
        <span className="size-8 shrink-0 rounded-control border border-dashed border-rule-strong" aria-hidden="true" />
      ) : (
        <Avatar name={user.displayName} />
      )}
      <span className="flex min-w-0 flex-col">
        <span className="sr-only truncate text-sm leading-tight font-semibold xl:not-sr-only">
          <span className="sr-only">账户：</span>
          {user?.displayName ?? (profile.isError ? '身份未确认' : '正在确认身份…')}
        </span>
        {user !== undefined && (
          <span className="hidden truncate text-xs text-text-3 xl:block" aria-hidden="true">
            {user.username} · {user.roles.map(roleLabel).join('、')}
          </span>
        )}
      </span>
      <CaretDownIcon size={12} aria-hidden="true" className="shrink-0 text-text-3" />
    </>
  )
}

/** Stands in for the account trigger, with the same look, while the account menu's code loads. */
export function AccountSummary({ profile }: { profile: UseQueryResult<UserProfile> }): React.JSX.Element {
  return (
    <span className={MENU_TRIGGER_LOOK.chip}>
      <AccountTriggerContent profile={profile} />
    </span>
  )
}
