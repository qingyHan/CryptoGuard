import { CaretUpDownIcon } from '@phosphor-icons/react/dist/csr/CaretUpDown'
import type { UseQueryResult } from '@tanstack/react-query'

import { roleLabel, type UserProfile } from '@/domains/session'
import { Avatar, MENU_TRIGGER_LOOK } from '@/shared/ui'

/**
 * The signed-in user as the account card shows them: avatar, name, and username with roles. Never a
 * guessed name while the profile is unknown. The card's accessible name is "账户：" and the name.
 */
export function AccountTriggerContent({ profile }: { profile: UseQueryResult<UserProfile> }): React.JSX.Element {
  const user = profile.data
  return (
    <>
      {user === undefined ? (
        <span className="size-8 shrink-0 rounded-full border border-dashed border-rule-strong" aria-hidden="true" />
      ) : (
        <Avatar name={user.displayName} />
      )}
      <span className="flex min-w-0 flex-1 flex-col">
        <span className="truncate text-sm font-medium">
          <span className="sr-only">账户：</span>
          {user?.displayName ?? (profile.isError ? '身份未确认' : '正在确认身份…')}
        </span>
        {user !== undefined && (
          <span className="truncate text-xs text-text-3" aria-hidden="true">
            {user.username} · {user.roles.map(roleLabel).join('、')}
          </span>
        )}
      </span>
      <CaretUpDownIcon size={14} aria-hidden="true" className="shrink-0 text-text-3" />
    </>
  )
}

/** Stands in for the account card, with the same look, while the account menu's code loads. */
export function AccountSummary({ profile }: { profile: UseQueryResult<UserProfile> }): React.JSX.Element {
  return (
    <span className={MENU_TRIGGER_LOOK.card}>
      <AccountTriggerContent profile={profile} />
    </span>
  )
}
