import { ArrowClockwiseIcon } from '@phosphor-icons/react/dist/csr/ArrowClockwise'
import { SignOutIcon } from '@phosphor-icons/react/dist/csr/SignOut'
import { UserGearIcon } from '@phosphor-icons/react/dist/csr/UserGear'
import type { UseQueryResult } from '@tanstack/react-query'

import { roleLabel, type UserProfile } from '@/domains/session'
import { Menu, MenuContent, MenuHeader, MenuItem, MenuSeparator, MenuTrigger } from '@/shared/ui'

import { AccountTriggerContent } from './AccountSummary'

export interface AccountMenuProps {
  profile: UseQueryResult<UserProfile>
  onOpenSettings: () => void
  onSignOut: () => void
}

/**
 * Who is signed in, and the way to their settings and out. Until the profile arrives, or if it cannot
 * be read, the menu says so instead of showing a guessed name.
 */
export function AccountMenu({ profile, onOpenSettings, onSignOut }: AccountMenuProps): React.JSX.Element {
  const user = profile.data
  return (
    <Menu>
      <MenuTrigger look="chip">
        <AccountTriggerContent profile={profile} />
      </MenuTrigger>
      <MenuContent align="end" side="bottom">
        <MenuHeader>
          {user === undefined ? (
            <p className="text-sm text-text-2">{profile.isError ? '无法确认当前身份。' : '正在确认身份…'}</p>
          ) : (
            <div className="flex flex-col gap-0.5">
              <p className="text-sm font-medium text-text-1">{user.displayName}</p>
              <p className="text-xs text-text-2">
                {user.username} · {user.roles.map(roleLabel).join('、')}
              </p>
            </div>
          )}
        </MenuHeader>
        {profile.isError && (
          <MenuItem
            icon={<ArrowClockwiseIcon size={16} />}
            onClick={() => {
              void profile.refetch()
            }}
          >
            重新确认身份
          </MenuItem>
        )}
        <MenuSeparator />
        <MenuItem icon={<UserGearIcon size={16} />} onClick={onOpenSettings}>
          账户与设置
        </MenuItem>
        <MenuItem icon={<SignOutIcon size={16} />} onClick={onSignOut}>
          退出登录…
        </MenuItem>
      </MenuContent>
    </Menu>
  )
}
