/*
 * Kept apart from Menu.tsx so a stand-in can share the trigger's look without loading Base UI's menu.
 */
/** The look of a menu trigger, shared with stand-ins shown while a menu's code loads. */
export const MENU_TRIGGER_LOOK = {
  inline:
    'inline-flex h-9 items-center gap-2 rounded-control px-2 text-sm text-text-1 transition-colors duration-150 ease-out hover:bg-ink-2 data-popup-open:bg-ink-2',
  card: 'flex w-full items-center gap-2.5 rounded-control px-2.5 py-2 text-left text-text-1 transition-colors duration-150 ease-out hover:bg-ink-2 data-popup-open:bg-ink-2',
  /** A compact trigger for a bar: avatar first, the name beside it on wide screens. */
  chip: 'inline-flex h-10 items-center gap-2 rounded-control py-1 pr-2 pl-1 text-left text-text-1 transition-colors duration-150 ease-out hover:bg-ink-2 data-popup-open:bg-ink-2',
} as const
