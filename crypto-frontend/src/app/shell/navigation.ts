/**
 * The workspaces the top bar and the command palette offer. One entry per route that exists:
 * links are type-checked against the route tree, so a workspace appears here when its page ships.
 */
import type { Icon } from '@phosphor-icons/react'
import { ArrowsLeftRightIcon } from '@phosphor-icons/react/dist/csr/ArrowsLeftRight'
import { BellIcon } from '@phosphor-icons/react/dist/csr/Bell'
import { ClockCounterClockwiseIcon } from '@phosphor-icons/react/dist/csr/ClockCounterClockwise'
import { BrainIcon } from '@phosphor-icons/react/dist/csr/Brain'
import { ChartLineUpIcon } from '@phosphor-icons/react/dist/csr/ChartLineUp'
import { CubeIcon } from '@phosphor-icons/react/dist/csr/Cube'
import { FlaskIcon } from '@phosphor-icons/react/dist/csr/Flask'
import { GaugeIcon } from '@phosphor-icons/react/dist/csr/Gauge'
import { GearSixIcon } from '@phosphor-icons/react/dist/csr/GearSix'
import { SlidersHorizontalIcon } from '@phosphor-icons/react/dist/csr/SlidersHorizontal'
import { SparkleIcon } from '@phosphor-icons/react/dist/csr/Sparkle'
import { ListChecksIcon } from '@phosphor-icons/react/dist/csr/ListChecks'
import { HardDrivesIcon } from '@phosphor-icons/react/dist/csr/HardDrives'
import { TreeStructureIcon } from '@phosphor-icons/react/dist/csr/TreeStructure'
import { ShieldWarningIcon } from '@phosphor-icons/react/dist/csr/ShieldWarning'
import { SwatchesIcon } from '@phosphor-icons/react/dist/csr/Swatches'
import type { LinkProps } from '@tanstack/react-router'

import { hasAnyRole } from '@/domains/session'

/** The four task groups of the top bar, in the order a shift works through them (07 §1–4). */
type NavigationGroupId = 'observe' | 'investigate' | 'verify' | 'operate'

export interface NavigationEntry {
  to: NonNullable<LinkProps['to']>
  label: string
  /** Extra words the command palette matches, such as the English name and pinyin. */
  keywords: readonly string[]
  icon: Icon
  /**
   * `footer` entries are reached from the account area (the settings button), apart from the task
   * groups; `palette` entries are reached only from the command palette (working pages such as the
   * design walkthrough).
   */
  group: NavigationGroupId | 'footer' | 'palette'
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
    to: '/dashboard',
    label: '运行总览',
    keywords: ['dashboard', 'overview', 'yunxing', 'zonglan', '总览', '健康'],
    icon: GaugeIcon,
    group: 'observe',
  },
  {
    to: '/market',
    label: '行情中心',
    keywords: ['market', 'hangqing', 'kline', 'K 线', '多源', '融合价'],
    icon: ChartLineUpIcon,
    group: 'observe',
  },
  {
    to: '/arbitrage',
    label: '套利监控',
    keywords: ['arbitrage', 'taoli', '套利', '价差', '跨所', 'spread'],
    icon: ArrowsLeftRightIcon,
    group: 'observe',
  },
  {
    to: '/alerts',
    label: '预警管理',
    keywords: ['alerts', 'yujing', '预警', '告警', 'gaojing', '通知路由'],
    icon: BellIcon,
    group: 'investigate',
  },
  {
    to: '/copilot',
    label: '智能研判',
    keywords: ['copilot', 'yanpan', '研判', '会话', '对话', 'rule', 'replay', '反事实'],
    icon: SparkleIcon,
    group: 'investigate',
  },
  {
    to: '/analysis',
    label: '深度分析',
    keywords: ['analysis', 'fenxi', '分析', '风控', '共振', '模型', 'risk'],
    icon: BrainIcon,
    group: 'investigate',
  },
  {
    to: '/models',
    label: '模型治理',
    keywords: ['models', 'moxing', '模型', '治理', 'champion', 'registry', '晋升', '回滚'],
    icon: CubeIcon,
    group: 'investigate',
  },
  {
    to: '/strategies',
    label: '策略配置',
    keywords: ['strategies', 'celue', '策略', '监控规则', '阈值', 'rule'],
    icon: SlidersHorizontalIcon,
    group: 'verify',
  },
  {
    to: '/backtest',
    label: '策略回测',
    keywords: ['backtest', 'huice', '回测', '历史', 'MACD', 'RSI', '布林', 'KDJ'],
    icon: ClockCounterClockwiseIcon,
    group: 'verify',
  },
  {
    to: '/paper-trading',
    label: '模拟盘',
    keywords: ['paper', 'moni', '模拟', '模拟盘', '纸面交易', '实时 Bar'],
    icon: FlaskIcon,
    group: 'verify',
  },
  {
    to: '/dq-quarantine',
    label: '质量隔离台',
    keywords: ['dq', 'quarantine', 'geli', '隔离', '数据质量', '人工接管', '事件确认'],
    icon: ShieldWarningIcon,
    group: 'operate',
  },
  {
    to: '/symbol-management',
    label: '交易对管理',
    keywords: ['symbols', 'jiaoyidui', '交易对', '候选', '映射中心', '导入', '同步目录'],
    icon: ListChecksIcon,
    group: 'operate',
    roles: ['ROLE_ADMIN'],
  },
  {
    to: '/storage-governance',
    label: '存储治理',
    keywords: ['storage', 'cunchu', '存储', '容量', '磁盘', '保留策略', '清理', 'TTL'],
    icon: HardDrivesIcon,
    group: 'operate',
    roles: ['ROLE_ADMIN', 'ROLE_OPS'],
  },
  {
    to: '/data-lineage',
    label: '数据血缘',
    keywords: ['lineage', 'xueyuan', '血缘', '链路', '拓扑', '上下游', '影响面'],
    icon: TreeStructureIcon,
    group: 'operate',
  },
  {
    to: '/settings',
    label: '设置',
    keywords: ['settings', 'shezhi', '账户', 'zhanghu'],
    icon: GearSixIcon,
    group: 'footer',
  },
  {
    to: '/design',
    label: '设计走查',
    keywords: ['design', 'sheji', '组件', '设计系统'],
    icon: SwatchesIcon,
    group: 'palette',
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
  /** Reached only from the command palette. */
  paletteOnly: NavigationEntry[]
}

/**
 * What a user with `roles` may open, grouped in the top bar's order. Groups the role check leaves
 * empty are dropped, so the bar never offers a menu with nothing in it.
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
    paletteOnly: allowed.filter((entry) => entry.group === 'palette'),
  }
}
