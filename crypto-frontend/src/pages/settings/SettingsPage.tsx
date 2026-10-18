import { ShieldCheckIcon } from '@phosphor-icons/react/dist/csr/ShieldCheck'
import { SignOutIcon } from '@phosphor-icons/react/dist/csr/SignOut'
import { useQuery } from '@tanstack/react-query'
import { useState, type ReactNode } from 'react'

import { SignOutDialog, roleLabel, sessionQueries, type UserProfile } from '@/domains/session'
import type { Platform } from '@/shared/lib/platform'
import { Avatar, Badge, Button, PageHeader } from '@/shared/ui'

import { AppearanceSettings } from './AppearanceSettings'

export interface SettingsPageProps {
  platform: Platform
}

/** Settings: who is signed in and how the session works, and this browser's appearance. */
export function SettingsPage({ platform }: SettingsPageProps): React.JSX.Element {
  const profile = useQuery(sessionQueries.me(platform))
  const [signOutOpen, setSignOutOpen] = useState(false)

  return (
    <div className="mx-auto flex w-full max-w-5xl flex-col gap-8 px-4 py-8 md:px-8">
      <PageHeader title="设置" question="你的账户，以及这台浏览器上的偏好。" />

      <SettingsSection id="account" title="账户" summary="当前登录的身份，以及会话如何保持。">
        <div className="rounded-panel border border-rule bg-ink-1">
          {profile.data === undefined ? (
            <ProfileUnavailable
              failed={profile.isError}
              retrying={profile.isFetching}
              onRetry={() => {
                void profile.refetch()
              }}
            />
          ) : (
            <Identity user={profile.data} />
          )}
          <div className="flex flex-col gap-4 border-t border-rule p-5 sm:flex-row sm:items-center sm:justify-between">
            <p className="flex max-w-xl gap-2.5 text-sm text-text-2">
              <ShieldCheckIcon size={18} aria-hidden="true" className="mt-px shrink-0 text-text-3" />
              访问令牌只保存在本标签页的内存中；刷新或新开标签页时，通过安全 Cookie 静默续期。
            </p>
            <Button
              onClick={() => {
                setSignOutOpen(true)
              }}
            >
              <SignOutIcon size={16} aria-hidden="true" />
              退出登录
            </Button>
          </div>
        </div>
      </SettingsSection>

      <SettingsSection id="appearance" title="外观" summary="这台浏览器上的主题与涨跌颜色。">
        <AppearanceSettings controller={platform.appearance} />
      </SettingsSection>

      <SignOutDialog platform={platform} open={signOutOpen} onOpenChange={setSignOutOpen} />
    </div>
  )
}

interface SettingsSectionProps {
  id: string
  title: string
  summary: string
  children: ReactNode
}

/** One area of settings: its name and purpose on the left, its content on the right. */
function SettingsSection({ id, title, summary, children }: SettingsSectionProps): React.JSX.Element {
  const headingId = `${id}-heading`
  return (
    <section
      aria-labelledby={headingId}
      className="grid gap-4 border-t border-rule pt-6 md:grid-cols-[13rem_1fr] md:gap-8"
    >
      <div className="flex flex-col gap-1">
        <h2 id={headingId} className="text-md font-semibold text-text-1">
          {title}
        </h2>
        <p className="text-sm text-text-2">{summary}</p>
      </div>
      {children}
    </section>
  )
}

function Identity({ user }: { user: UserProfile }): React.JSX.Element {
  return (
    <div className="flex flex-col gap-5 p-5">
      <div className="flex items-center gap-4">
        <Avatar name={user.displayName} size="lg" />
        <div className="flex min-w-0 flex-col">
          <p className="truncate text-lg font-semibold text-text-1">{user.displayName}</p>
          <p className="truncate text-sm text-text-2">{user.username}</p>
        </div>
      </div>
      <dl className="grid grid-cols-[6rem_1fr] gap-x-4 gap-y-3 text-sm">
        <dt className="text-text-2">用户 ID</dt>
        <dd className="text-text-1 tabular">{user.userId}</dd>
        <dt className="text-text-2">租户</dt>
        <dd className="text-text-1 tabular">{user.tenantId ?? '未分配租户'}</dd>
        <dt className="text-text-2">角色</dt>
        <dd className="flex flex-wrap gap-1.5">
          {user.roles.map((role) => (
            <Badge key={role}>{roleLabel(role)}</Badge>
          ))}
        </dd>
      </dl>
    </div>
  )
}

interface ProfileUnavailableProps {
  failed: boolean
  retrying: boolean
  onRetry: () => void
}

/** While the profile loads, and if it cannot be read: never a guessed name or role. */
function ProfileUnavailable({ failed, retrying, onRetry }: ProfileUnavailableProps): React.JSX.Element {
  if (!failed) {
    return (
      <div className="flex items-center gap-4 p-5" aria-busy="true">
        <span className="size-12 shrink-0 rounded-full bg-ink-2" aria-hidden="true" />
        <p className="text-sm text-text-2">正在确认身份…</p>
      </div>
    )
  }
  return (
    <div className="flex flex-col items-start gap-3 p-5">
      <div className="flex flex-col gap-1">
        <p className="font-medium text-text-1">无法确认身份</p>
        <p className="text-sm text-text-2">读取账户资料失败，你的会话仍然有效。可以稍后重试。</p>
      </div>
      <Button size="sm" disabled={retrying} onClick={onRetry}>
        {retrying ? '正在重试…' : '重试'}
      </Button>
    </div>
  )
}
