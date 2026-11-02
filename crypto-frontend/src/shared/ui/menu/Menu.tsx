import { Menu as BaseMenu } from '@base-ui/react/menu'
import type { ReactNode } from 'react'

import { OVERLAY_SURFACE, POP_TRANSITION } from '../surface'
import { MENU_TRIGGER_LOOK } from './trigger-look'

/** A menu of actions opened from a trigger; arrow keys move between items, typing jumps to one. */
export const Menu = BaseMenu.Root

export interface MenuTriggerProps {
  children: ReactNode
  /** Accessible name when the trigger's own content does not say what the menu is for. */
  label?: string
  /** `inline` sits in a toolbar; `card` fills its container, like the account card in the sidebar. */
  look?: keyof typeof MENU_TRIGGER_LOOK
}

export function MenuTrigger({ children, label, look = 'inline' }: MenuTriggerProps): React.JSX.Element {
  return (
    <BaseMenu.Trigger aria-label={label} className={MENU_TRIGGER_LOOK[look]}>
      {children}
    </BaseMenu.Trigger>
  )
}

export interface MenuContentProps {
  children: ReactNode
  align?: 'start' | 'center' | 'end'
  side?: 'top' | 'bottom' | 'left' | 'right'
}

export function MenuContent({ children, align = 'start', side = 'bottom' }: MenuContentProps): React.JSX.Element {
  return (
    <BaseMenu.Portal>
      <BaseMenu.Positioner sideOffset={6} align={align} side={side} className="z-50 outline-none">
        <BaseMenu.Popup className={`${OVERLAY_SURFACE} ${POP_TRANSITION} min-w-48 p-1 outline-none`}>
          {children}
        </BaseMenu.Popup>
      </BaseMenu.Positioner>
    </BaseMenu.Portal>
  )
}

export interface MenuItemProps {
  children: ReactNode
  /** Drawn before the text; decorative. */
  icon?: ReactNode
  onClick: () => void
}

export function MenuItem({ children, icon, onClick }: MenuItemProps): React.JSX.Element {
  return (
    <BaseMenu.Item
      onClick={onClick}
      className="flex h-8 cursor-default items-center gap-2.5 rounded-control px-2.5 text-sm text-text-1 outline-none select-none data-highlighted:bg-ink-2"
    >
      {icon !== undefined && (
        <span aria-hidden="true" className="flex text-text-2">
          {icon}
        </span>
      )}
      {children}
    </BaseMenu.Item>
  )
}

/** Non-interactive heading at the top of a menu, such as who is signed in. */
export function MenuHeader({ children }: { children: ReactNode }): React.JSX.Element {
  return <div className="px-2.5 pt-1.5 pb-2">{children}</div>
}

export function MenuSeparator(): React.JSX.Element {
  return <BaseMenu.Separator className="mx-1 my-1 h-px bg-rule" />
}
