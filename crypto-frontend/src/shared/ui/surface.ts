/**
 * Looks shared by the floating parts of the design system. Overlays are the only elevated surfaces
 * (04 §4): panel colour, a hairline rule, the overlay radius and the overlay shadow.
 */
export const OVERLAY_SURFACE = 'rounded-overlay border border-rule bg-ink-1 shadow-overlay'

/** Enter and leave transitions driven by Base UI's data-starting-style / data-ending-style (04 §8). */
export const POP_TRANSITION =
  'origin-(--transform-origin) transition-[opacity,scale] duration-150 ease-out data-ending-style:scale-[0.97] data-ending-style:opacity-0 data-ending-style:duration-100 data-starting-style:scale-[0.97] data-starting-style:opacity-0'
