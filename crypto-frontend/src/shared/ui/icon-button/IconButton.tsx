import { cva, type VariantProps } from 'class-variance-authority'
import type { ButtonHTMLAttributes, Ref } from 'react'

import { cn } from '@/shared/lib/cn'

const iconButtonVariants = cva(
  'inline-flex shrink-0 items-center justify-center rounded-control transition-colors duration-150 ease-out active:translate-y-px disabled:cursor-not-allowed disabled:opacity-50',
  {
    variants: {
      variant: {
        ghost: 'text-text-2 hover:bg-ink-2 hover:text-text-1',
        secondary: 'border border-rule-strong bg-ink-1 text-text-1 hover:bg-ink-2',
      },
      size: {
        sm: 'size-7',
        md: 'size-9',
      },
    },
    defaultVariants: { variant: 'ghost', size: 'md' },
  },
)

export interface IconButtonProps
  extends Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'aria-label'>, VariantProps<typeof iconButtonVariants> {
  /** The button's accessible name: an icon alone says nothing to a screen reader. */
  label: string
  ref?: Ref<HTMLButtonElement>
}

/** A button that shows only an icon; `label` names it for assistive technology. */
export function IconButton({
  label,
  variant,
  size,
  className,
  type = 'button',
  ref,
  ...props
}: IconButtonProps): React.JSX.Element {
  return (
    <button
      ref={ref}
      type={type}
      aria-label={label}
      className={cn(iconButtonVariants({ variant, size }), className)}
      {...props}
    />
  )
}
