import { ArrowRightIcon } from '@phosphor-icons/react/dist/csr/ArrowRight'
import { MagnifyingGlassIcon } from '@phosphor-icons/react/dist/csr/MagnifyingGlass'
import { CircleHalfIcon } from '@phosphor-icons/react/dist/csr/CircleHalf'
import { SignOutIcon } from '@phosphor-icons/react/dist/csr/SignOut'
import { Command } from 'cmdk'
import type { ReactNode } from 'react'

import type { ThemePreference } from '@/shared/lib/appearance'
import { Dialog, Kbd } from '@/shared/ui'

import type { NavigationEntry } from './navigation'

export interface CommandPaletteProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  /** Pages the user may open, in rail order. */
  entries: readonly NavigationEntry[]
  onNavigate: (entry: NavigationEntry) => void
  onSignOut: () => void
  onTheme: (theme: ThemePreference) => void
}

const THEMES: readonly { theme: ThemePreference; label: string; keywords: readonly string[] }[] = [
  { theme: 'dark', label: '切换到深色主题', keywords: ['dark', 'theme', 'shense'] },
  { theme: 'light', label: '切换到浅色主题', keywords: ['light', 'theme', 'qianse'] },
  { theme: 'system', label: '主题跟随系统', keywords: ['system', 'theme', 'xitong'] },
]

const GROUP =
  'px-1 pb-1 [&_[cmdk-group-heading]]:px-2.5 [&_[cmdk-group-heading]]:pt-2.5 [&_[cmdk-group-heading]]:pb-1.5 [&_[cmdk-group-heading]]:text-2xs [&_[cmdk-group-heading]]:font-medium [&_[cmdk-group-heading]]:text-text-3'

interface PaletteItemProps {
  value: string
  keywords: readonly string[]
  icon: ReactNode
  hint?: string
  onSelect: () => void
  children: ReactNode
}

function PaletteItem({ value, keywords, icon, hint, onSelect, children }: PaletteItemProps): React.JSX.Element {
  return (
    <Command.Item
      value={value}
      keywords={[...keywords]}
      onSelect={onSelect}
      className="group flex h-10 cursor-default items-center gap-3 rounded-control px-2.5 text-sm text-text-1 select-none data-[selected=true]:bg-ink-2"
    >
      <span aria-hidden="true" className="flex text-text-2">
        {icon}
      </span>
      <span className="flex-1">{children}</span>
      {hint !== undefined && <span className="text-xs text-text-3">{hint}</span>}
      <ArrowRightIcon
        size={14}
        aria-hidden="true"
        className="text-text-3 opacity-0 transition-opacity duration-100 group-data-[selected=true]:opacity-100"
      />
    </Command.Item>
  )
}

/**
 * Ctrl/⌘ K: jump to any page or run a common action by typing. Matches Chinese names as well as the
 * English names and pinyin each entry lists.
 */
export function CommandPalette({
  open,
  onOpenChange,
  entries,
  onNavigate,
  onSignOut,
  onTheme,
}: CommandPaletteProps): React.JSX.Element {
  return (
    <Dialog open={open} onOpenChange={onOpenChange} title="命令面板" hideTitle placement="top" width="md">
      <Command label="命令面板" loop className="flex min-h-0 flex-col">
        <div className="flex items-center gap-3 border-b border-rule px-4">
          <MagnifyingGlassIcon size={18} aria-hidden="true" className="shrink-0 text-text-3" />
          <Command.Input
            placeholder="搜索页面与操作…"
            className="h-13 min-w-0 flex-1 bg-transparent text-md text-text-1 outline-none placeholder:text-text-3"
          />
        </div>
        <Command.List className="max-h-80 min-h-0 overflow-y-auto py-1">
          <Command.Empty className="px-4 py-8 text-center text-sm text-text-2">没有匹配的页面或操作</Command.Empty>
          <Command.Group heading="跳转" className={GROUP}>
            {entries.map((entry) => {
              const { icon: Icon } = entry
              return (
                <PaletteItem
                  key={entry.to}
                  value={entry.label}
                  keywords={entry.keywords}
                  icon={<Icon size={18} />}
                  hint="页面"
                  onSelect={() => {
                    onNavigate(entry)
                  }}
                >
                  {entry.label}
                </PaletteItem>
              )
            })}
          </Command.Group>
          <Command.Group heading="外观" className={GROUP}>
            {THEMES.map(({ theme, label, keywords }) => (
              <PaletteItem
                key={theme}
                value={label}
                keywords={keywords}
                icon={<CircleHalfIcon size={18} />}
                onSelect={() => {
                  onTheme(theme)
                }}
              >
                {label}
              </PaletteItem>
            ))}
          </Command.Group>
          <Command.Group heading="账户" className={GROUP}>
            <PaletteItem
              value="退出登录"
              keywords={['logout', 'sign out', 'tuichu']}
              icon={<SignOutIcon size={18} />}
              onSelect={onSignOut}
            >
              退出登录…
            </PaletteItem>
          </Command.Group>
        </Command.List>
        <div className="flex items-center gap-4 border-t border-rule px-4 py-2 text-xs text-text-3">
          <span className="flex items-center gap-1.5">
            <Kbd>↑</Kbd>
            <Kbd>↓</Kbd>
            选择
          </span>
          <span className="flex items-center gap-1.5">
            <Kbd>Enter</Kbd>
            执行
          </span>
          <span className="flex items-center gap-1.5">
            <Kbd>Esc</Kbd>
            关闭
          </span>
        </div>
      </Command>
    </Dialog>
  )
}
