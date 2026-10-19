import { cva, type VariantProps } from 'class-variance-authority'

import { cn } from '@/shared/lib/cn'

const avatarVariants = cva(
  'inline-flex shrink-0 items-center justify-center rounded-control font-bold shadow-lift select-none',
  {
    variants: {
      size: {
        sm: 'size-6 text-2xs',
        md: 'size-8 text-xs',
        lg: 'size-12 text-md',
      },
    },
    defaultVariants: { size: 'md' },
  },
)

/** Solid fills with their audited label colours; a person keeps the same one wherever they appear. */
const TONES = [
  'bg-warning text-on-warning',
  'bg-accent text-on-accent',
  'bg-consensus text-on-consensus',
  'bg-quarantine text-on-quarantine',
  'bg-high text-on-high',
] as const

export interface AvatarProps extends VariantProps<typeof avatarVariants> {
  /** The person's name; its first character is drawn. */
  name: string
  className?: string
}

/** A person's initial on a solid colour chosen from their name. Decorative: the name is written next to it. */
export function Avatar({ name, size, className }: AvatarProps): React.JSX.Element {
  const trimmed = name.trim()
  // The first code point, so a CJK character or a letter outside the BMP is drawn whole.
  const first = trimmed.codePointAt(0)
  const initial = first === undefined ? '' : String.fromCodePoint(first).toUpperCase()
  let seed = 0
  for (let index = 0; index < trimmed.length; index += 1) seed += trimmed.charCodeAt(index)
  return (
    <span aria-hidden="true" className={cn(avatarVariants({ size }), TONES[seed % TONES.length], className)}>
      {initial}
    </span>
  )
}
