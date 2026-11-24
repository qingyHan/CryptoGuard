import { PaintBrushIcon } from '@phosphor-icons/react/dist/csr/PaintBrush'
import { ShieldCheckIcon } from '@phosphor-icons/react/dist/csr/ShieldCheck'
import { SignOutIcon } from '@phosphor-icons/react/dist/csr/SignOut'
import { UserCircleIcon } from '@phosphor-icons/react/dist/csr/UserCircle'
import { useQuery, type UseQueryResult } from '@tanstack/react-query'
import { useState } from 'react'

import {
  SignOutDialog,
  SignOutEverywhere,
  hasAnyRole,
  roleLabel,
  sessionQueries,
  type UserProfile,
} from '@/domains/session'
import type { Platform } from '@/shared/lib/platform'
import { Avatar, Button, PageHeader, Tag } from '@/shared/ui'

import { AiModelsSection } from './AiModelsSection'
import { AppearanceSettings } from './AppearanceSettings'
import { DiagnosticsSection } from './DiagnosticsSection'
import { SettingsSection } from './SettingsSection'
import { SystemConsolesSection } from './SystemConsolesSection'

export interface SettingsPageProps {
  platform: Platform
}

/** Which administrative areas the signed-in user may see, judged from the server's own profile. */
function areasFor(profile: UseQueryResult<UserProfile>): { ai: boolean; consoles: boolean } {
  const roles = profile.data?.roles ?? []
  return { ai: hasAnyRole(roles, ['ROLE_ADMIN']), consoles: hasAnyRole(roles, ['ROLE_ADMIN', 'ROLE_OPS']) }
}

/**
 * Settings: the account and its session, this browser's appearance, — for administrators and
 * operators — the model configuration and the external consoles, and this tab's diagnostics. An index at the side jumps between
 * the areas on wide screens.
 */
export function SettingsPage({ platform }: SettingsPageProps): React.JSX.Element {
  const profile = useQuery(sessionQueries.me(platform))
  const [signOutOpen, setSignOutOpen] = useState(false)
  const areas = areasFor(profile)
  const index = [
    { id: 'account', label: '账户' },
    { id: 'appearance', label: '外观' },
    ...(areas.ai ? [{ id: 'ai', label: 'AI 与模型' }] : []),
    ...(areas.consoles ? [{ id: 'consoles', label: '系统控制台' }] : []),
    { id: 'diagnostics', label: '诊断' },
  ]

  return (
    <div className="px-4 pt-8 pb-20 lg:px-8">
      <PageHeader title="设置" />
      <div className="mt-8 grid gap-10 lg:grid-cols-[13rem_minmax(0,1fr)]">
        <nav aria-label="设置分区" className="hidden lg:block">
          <ul className="sticky top-32 flex flex-col gap-0.5">
            {index.map(({ id, label }) => (
              <li key={id}>
                <a
                  href={`#${id}`}
                  className="flex h-9 items-center rounded-control px-3 text-sm font-medium text-text-2 transition-colors duration-150 ease-out hover:bg-ink-2 hover:text-text-1"
                >
                  {label}
                </a>
              </li>
            ))}
          </ul>
        </nav>

        <div className="flex max-w-[60rem] min-w-0 flex-col gap-14">
          <SettingsSection
            id="account"
            title="账户"
            icon={<UserCircleIcon size={20} weight="duotone" aria-hidden="true" />}
          >
            <div className="overflow-hidden rounded-panel bg-ink-1 shadow-panel">
              <div className="flex flex-wrap items-center gap-6 p-6">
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
                <SignOutEverywhere platform={platform} />
              </div>
              <p className="flex gap-2.5 bg-ink-2 px-6 py-3.5 text-sm text-text-2">
                <ShieldCheckIcon
                  size={18}
                  weight="duotone"
                  aria-hidden="true"
                  className="mt-px shrink-0 text-consensus-fg"
                />
                访问令牌只保存在本标签页的内存中；刷新或新开标签页时，通过安全 Cookie 静默续期。
              </p>
            </div>
          </SettingsSection>

          <SettingsSection
            id="appearance"
            title="外观"
            icon={<PaintBrushIcon size={20} weight="duotone" aria-hidden="true" />}
          >
            <AppearanceSettings />
          </SettingsSection>

          {areas.ai && <AiModelsSection platform={platform} />}
          {areas.consoles && <SystemConsolesSection platform={platform} />}
          {profile.isError && (
            <output className="block rounded-panel bg-ink-1 p-5 text-sm text-text-2 shadow-panel">
              无法确认身份，管理分区（AI 与模型、系统控制台）暂不显示；确认身份后会自动出现。
            </output>
          )}
          <DiagnosticsSection />
        </div>
      </div>

      <SignOutDialog platform={platform} open={signOutOpen} onOpenChange={setSignOutOpen} />
    </div>
  )
}

function Identity({ user }: { user: UserProfile }): React.JSX.Element {
  return (
    <div className="flex min-w-[16rem] flex-1 items-center gap-5">
      <Avatar name={user.displayName} size="lg" />
      <div className="flex min-w-0 flex-col gap-1.5">
        <p className="truncate text-xl font-bold tracking-tight text-text-1">{user.displayName}</p>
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
        <div className="flex flex-wrap gap-1.5">
          {user.roles.map((role) => (
            <Tag key={role} tone="brand">
              {roleLabel(role)}
            </Tag>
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
        <span className="size-12 shrink-0 rounded-control bg-ink-2" aria-hidden="true" />
        <p className="text-sm text-text-2">正在确认身份…</p>
      </div>
    )
  }
  return (
    <div className="flex flex-1 flex-col items-start gap-3">
      <div className="flex flex-col gap-1">
        <p className="font-semibold text-text-1">无法确认身份</p>
        <p className="text-sm text-text-2">读取账户资料失败，你的会话仍然有效。可以稍后重试。</p>
      </div>
      <Button size="sm" disabled={retrying} onClick={onRetry}>
        {retrying ? '正在重试…' : '重试'}
      </Button>
    </div>
  )
}
