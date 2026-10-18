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
    <div className="flex w-full max-w-[1100px] flex-col px-4 pt-6 pb-16 md:px-7">
      <div className="pb-6">
        <PageHeader title="设置" question="你的账户，以及这台浏览器上的偏好。" />
      </div>

      <SettingsSection id="account" title="账户" summary="当前登录的身份，以及会话如何保持。">
        <div className="rounded-panel border border-rule bg-ink-1">
          <div className="flex flex-wrap items-center gap-[18px] p-5">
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
            <Button
              onClick={() => {
                setSignOutOpen(true)
              }}
            >
              <SignOutIcon size={16} aria-hidden="true" />
              退出登录
            </Button>
          </div>
          <p className="flex gap-2.5 border-t border-rule px-5 py-3 text-sm text-text-3">
            <ShieldCheckIcon size={17} aria-hidden="true" className="mt-0.5 shrink-0" />
            访问令牌只保存在本标签页的内存中；刷新或新开标签页时，通过安全 Cookie 静默续期。
          </p>
        </div>
      </SettingsSection>

      <SettingsSection id="appearance" title="外观" summary="这台浏览器上的主题、涨跌颜色与表格密度。">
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
      className="grid gap-3 border-t border-rule py-[22px] md:grid-cols-[220px_minmax(0,1fr)] md:gap-8"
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
    <div className="flex min-w-[200px] flex-1 items-center gap-4">
      <Avatar name={user.displayName} size="lg" />
      <div className="flex min-w-0 flex-col gap-1">
        <p className="truncate text-lg font-semibold text-text-1">{user.displayName}</p>
        <p className="truncate text-sm text-text-3">
          <span>{user.username}</span> · 用户 ID <span className="tabular">{user.userId}</span> ·{' '}
          {user.tenantId === null ? (
            '未分配租户'
          ) : (
            <>
              租户 <span className="tabular">{user.tenantId}</span>
            </>
          )}
        </p>
        <div className="mt-1 flex flex-wrap gap-1.5">
          {user.roles.map((role) => (
            <Badge key={role}>{roleLabel(role)}</Badge>
          ))}
        </div>
      </div>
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
      <div className="flex flex-1 items-center gap-4" aria-busy="true">
        <span className="size-12 shrink-0 rounded-full bg-ink-2" aria-hidden="true" />
        <p className="text-sm text-text-2">正在确认身份…</p>
      </div>
    )
  }
  return (
    <div className="flex flex-1 flex-col items-start gap-3">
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
