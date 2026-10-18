/**
 * Recognises a dot or hairline drawn in a semantic colour's graphic tier — the faint tier meant for
 * filled areas (04 §2.3). Shared by the line rule (one class string) and the syntax rule (every class
 * list a cva/cn call or a className expression can produce).
 *
 * A mark is a box whose fill is `bg-<semantic>` / `fill-<semantic>` and whose size is small: a line
 * whose short side is at most 4px (`h-px`, `h-1`, `w-[3px]`), or a dot of at most 8px (`size-2`,
 * `size-[0.5rem]`). A bar of 6px or more (`h-1.5 w-full`) is an area. Size and colour pair up only
 * when they style the same box: variants that change state or breakpoint (`hover:`, `md:`,
 * `data-[state=open]:`, `group-hover:`) are stripped, but variants that style another box
 * (`before:`, `after:`, `*:`, `[&>i]:`) keep their classes apart.
 */
const SEMANTIC = 'critical|high|warning|info|consensus|drift|quarantine|up|down'
/** A graphic-tier fill, with or without an opacity modifier: `bg-warning`, `bg-warning/60`, `fill-drift/[0.6]`. */
const GRAPHIC_FILL = new RegExp(String.raw`^(bg|fill)-(${SEMANTIC})(/(\d+|\[[^\]]*\]|\([^)]*\)))?$`)

/** The longest short side of a line, and the largest dot, in px. */
const LINE_MAX_PX = 4
const DOT_MAX_PX = 8

/** Variants that style another box than the element itself. */
const OTHER_BOX = new Set([
  'before',
  'after',
  'marker',
  'placeholder',
  'file',
  'selection',
  'first-letter',
  'first-line',
  'backdrop',
  'details-content',
  '*',
  '**',
])

/** Splits `md:[&>i]:bg-x/60` into its variants and utility, ignoring colons inside brackets. */
function split(token: string): { variants: string[]; utility: string } {
  const parts: string[] = []
  let depth = 0
  let start = 0
  for (let index = 0; index < token.length; index += 1) {
    const char = token[index]
    if (char === '[' || char === '(') depth += 1
    else if (char === ']' || char === ')') depth -= 1
    else if (char === ':' && depth === 0) {
      parts.push(token.slice(start, index))
      start = index + 1
    }
  }
  return { variants: parts, utility: token.slice(start) }
}

/**
 * Whether a variant styles another box. An arbitrary variant does when, after its last `&` and
 * outside any parentheses, it crosses a combinator or names a pseudo-element (`[&>i]`, `[&_svg]`,
 * `[&::after]`); one that only adds conditions to the element itself (`[&:hover]`, `[&:has(>i)]`,
 * `[.dark_&]`, `[@media(…)]`) does not.
 */
function stylesOtherBox(variant: string): boolean {
  if (variant.startsWith('[') && variant.endsWith(']')) {
    const selector = variant.slice(1, -1)
    const ampersand = selector.lastIndexOf('&')
    if (ampersand === -1) return false
    let rest = selector.slice(ampersand + 1)
    for (let previous = ''; previous !== rest;) {
      previous = rest
      rest = rest.replace(/\([^()]*\)/g, '')
    }
    return /[>_+~\s]|::/.test(rest)
  }
  return OTHER_BOX.has(variant)
}

/**
 * Size in px of a spacing value: `1.5` on the 4px scale, `px`, or an arbitrary `[3px]` / `[0.25rem]`.
 * A fraction (`w-1/4`) or any other value is relative to the container, so it has no size here.
 */
function spacingPx(value: string): number | undefined {
  if (value === 'px') return 1
  if (/^\d+(\.\d+)?$/.test(value)) return Number(value) * 4
  const arbitrary = /^\[(\d*\.?\d+)(px|rem)\]$/.exec(value)
  if (arbitrary === null) return undefined
  return Number(arbitrary[1]) * (arbitrary[2] === 'rem' ? 16 : 1)
}

interface Box {
  graphicFill: boolean
  /** Smallest height, width and size (both sides) set on the box, in px. */
  h: number
  w: number
}

function isMark(box: Box): boolean {
  return box.graphicFill && (Math.min(box.h, box.w) <= LINE_MAX_PX || Math.max(box.h, box.w) <= DOT_MAX_PX)
}

/** Whether one class list draws a small mark in a graphic tier, on any box it styles. */
export function drawsThinGraphicMark(classList: string): boolean {
  const boxes = new Map<string, Box>()
  for (const token of classList.split(/\s+/).filter(Boolean)) {
    const { variants, utility } = split(token.replace(/^!|!$/g, ''))
    const key = variants.filter(stylesOtherBox).join(':')
    const box = boxes.get(key) ?? { graphicFill: false, h: Infinity, w: Infinity }
    boxes.set(key, box)
    if (GRAPHIC_FILL.test(utility)) box.graphicFill = true
    const size = /^(h|w|size)-(.+)$/.exec(utility)
    const px = size === null ? undefined : spacingPx(size[2] ?? '')
    if (size === null || px === undefined) continue
    if (size[1] !== 'w') box.h = Math.min(box.h, px)
    if (size[1] !== 'h') box.w = Math.min(box.w, px)
  }
  return [...boxes.values()].some(isMark)
}
