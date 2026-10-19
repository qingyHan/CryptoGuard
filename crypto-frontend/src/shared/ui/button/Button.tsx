import { cva, type VariantProps } from 'class-variance-authority'
import type { ButtonHTMLAttributes, Ref } from 'react'

import { cn } from '@/shared/lib/cn'

const buttonVariants = cva(
  'inline-flex items-center justify-center gap-2 rounded-control font-medium whitespace-nowrap transition-colors duration-150 ease-out disabled:cursor-not-allowed disabled:opacity-50',
  {
    variants: {
      variant: {
        primary: 'bg-accent font-semibold text-on-accent shadow-lift hover:ring-4 hover:ring-accent/20',
        secondary: 'border border-rule-strong bg-ink-1 text-text-1 hover:bg-ink-2',
        ghost: 'text-text-2 hover:bg-ink-2 hover:text-text-1',
      },
      size: {
        sm: 'h-7 px-2.5 text-xs',
        md: 'h-9 px-4 text-sm',
        /** The one main action of a form, such as signing in. */
        lg: 'h-10 px-5 text-base',
      },
    },
    defaultVariants: { variant: 'secondary', size: 'md' },
  },
)

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement>, VariantProps<typeof buttonVariants> {
  ref?: Ref<HTMLButtonElement>
}

export function Button({ variant, size, className, type = 'button', ref, ...props }: ButtonProps): React.JSX.Element {
  return <button ref={ref} type={type} className={cn(buttonVariants({ variant, size }), className)} {...props} />
}
