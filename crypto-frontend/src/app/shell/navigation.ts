/**
 * The workspaces the navigation rail and the command palette offer. One entry per route that exists:
 * links are type-checked against the route tree, so a workspace appears here when its page ships.
 */
import type { Icon } from '@phosphor-icons/react'
import { GearSixIcon } from '@phosphor-icons/react/dist/csr/GearSix'
import type { LinkProps } from '@tanstack/react-router'

import { hasAnyRole } from '@/domains/session'

/** The four task groups of the rail, in the order a shift works through them (07 §1–4). */
type NavigationGroupId = 'observe' | 'investigate' | 'verify' | 'operate'

export interface NavigationEntry {
  to: NonNullable<LinkProps['to']>
  label: string
  /** Extra words the command palette matches, such as the English name and pinyin. */
  keywords: readonly string[]
  icon: Icon
  /** `footer` entries sit at the bottom of the rail, apart from the task groups. */
  group: NavigationGroupId | 'footer'
  /** Roles of which the user needs one; absent means every signed-in user. */
  roles?: readonly string[]
}

const GROUP_ORDER: readonly { id: NavigationGroupId; label: string }[] = [
  { id: 'observe', label: '观察' },
  { id: 'investigate', label: '调查' },
  { id: 'verify', label: '验证' },
  { id: 'operate', label: '数据与运行' },
]

export const NAVIGATION: readonly NavigationEntry[] = [
  {
    to: '/settings',
    label: '设置',
    keywords: ['settings', 'shezhi', '账户', 'zhanghu'],
    icon: GearSixIcon,
    group: 'footer',
  },
]

interface NavigationGroup {
  id: NavigationGroupId
  label: string
  entries: NavigationEntry[]
}

export interface Navigation {
  groups: NavigationGroup[]
  footer: NavigationEntry[]
}

/**
 * What a user with `roles` may open, grouped in the rail's order. Groups the role check leaves empty
 * are dropped, so the rail never shows a heading with nothing under it.
 */
export function navigationFor(entries: readonly NavigationEntry[], roles: readonly string[]): Navigation {
  const allowed = entries.filter((entry) => hasAnyRole(roles, entry.roles))
  return {
    groups: GROUP_ORDER.map(({ id, label }) => ({
      id,
      label,
      entries: allowed.filter((entry) => entry.group === id),
    })).filter((group) => group.entries.length > 0),
    footer: allowed.filter((entry) => entry.group === 'footer'),
  }
}
