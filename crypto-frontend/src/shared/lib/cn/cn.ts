import { extendTailwindMerge } from 'tailwind-merge'

type ClassValue = string | false | null | undefined

/**
 * tailwind-merge only knows Tailwind's stock scales. Without being told about ours it would read the
 * readout text size as a colour and drop it next to a text colour, or keep both the cell and the panel
 * radius. These lists mirror the @theme blocks in shared/styles/base.css. (Class names are not written
 * out here: Tailwind generates CSS for any class name it finds, comments included.)
 */
export const TOKEN_SCALES = {
  text: ['2xs', 'xs', 'sm', 'base', 'md', 'lg', 'xl', 'readout'],
  radius: ['cell', 'control', 'panel', 'overlay'],
  shadow: ['overlay'],
  color: [
    'ink-0',
    'ink-1',
    'ink-2',
    'rule',
    'rule-strong',
    'text-1',
    'text-2',
    'text-3',
    'brand',
    'on-brand',
    'scrim',
    ...['critical', 'high', 'warning', 'info', 'consensus', 'drift', 'quarantine', 'up', 'down'].flatMap((role) => [
      role,
      `${role}-fg`,
    ]),
  ],
}

const twMerge = extendTailwindMerge({ extend: { theme: TOKEN_SCALES } })

/** Joins class names and resolves Tailwind conflicts (later classes win). */
export function cn(...values: readonly ClassValue[]): string {
  return twMerge(values.filter((value): value is string => typeof value === 'string' && value.length > 0).join(' '))
}
