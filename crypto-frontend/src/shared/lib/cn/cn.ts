type ClassValue = string | false | null | undefined

/**
 * Joins class names, skipping empty and falsy parts. It does not resolve conflicts between classes:
 * a component's own classes are final, and the `className` a caller passes adds only layout (width,
 * margin, placement within the parent's layout), which never collides with them (04 §9). Resolving
 * conflicts would need tailwind-merge, whose 9.5 KB the sign-in page's budget cannot carry.
 */
export function cn(...values: readonly ClassValue[]): string {
  return values.filter((value): value is string => typeof value === 'string' && value.length > 0).join(' ')
}
