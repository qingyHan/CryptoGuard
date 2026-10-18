import { CaretDownIcon } from '@phosphor-icons/react/dist/csr/CaretDown'
import type { UseQueryResult } from '@tanstack/react-query'

import type { UserProfile } from '@/domains/session'
import { Avatar } from '@/shared/ui'

/** The avatar and name the account menu's trigger shows; never a guessed name while the profile is unknown. */
export function AccountTriggerContent({ profile }: { profile: UseQueryResult<UserProfile> }): React.JSX.Element {
  const user = profile.data
  return (
    <>
      {user === undefined ? (
        <span className="size-8 rounded-full border border-dashed border-rule-strong" aria-hidden="true" />
      ) : (
        <Avatar name={user.displayName} />
      )}
      {/* The trigger's name: "账户：" for screen readers, then the name everyone sees from sm up. */}
      <span className="sr-only sm:not-sr-only sm:max-w-40 sm:truncate sm:text-sm">
        <span className="sr-only">账户：</span>
        {user?.displayName ?? (profile.isError ? '身份未确认' : '正在确认身份…')}
      </span>
      <CaretDownIcon size={12} aria-hidden="true" className="text-text-3" />
    </>
  )
}

/** Stands in for the account menu's trigger, with the same look, while the menu's code loads. */
export function AccountSummary({ profile }: { profile: UseQueryResult<UserProfile> }): React.JSX.Element {
  return (
    <span className="inline-flex h-9 items-center gap-2 rounded-control px-2 text-sm text-text-1">
      <AccountTriggerContent profile={profile} />
    </span>
  )
}
