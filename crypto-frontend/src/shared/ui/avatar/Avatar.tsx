import { cva, type VariantProps } from 'class-variance-authority'

import { cn } from '@/shared/lib/cn'

const avatarVariants = cva(
  'inline-flex shrink-0 items-center justify-center rounded-full bg-tint-brand font-medium text-brand select-none',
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

export interface AvatarProps extends VariantProps<typeof avatarVariants> {
  /** The person's name; its first character is drawn. */
  name: string
  className?: string
}

/** A person's initial on the brand tint. Decorative: the name is written next to it. */
export function Avatar({ name, size, className }: AvatarProps): React.JSX.Element {
  const trimmed = name.trim()
  // The first code point, so a CJK character or a letter outside the BMP is drawn whole.
  const first = trimmed.codePointAt(0)
  const initial = first === undefined ? '' : String.fromCodePoint(first).toUpperCase()
  return (
    <span aria-hidden="true" className={cn(avatarVariants({ size }), className)}>
      {initial}
    </span>
  )
}
