/**
 * Recognises a dot or hairline drawn in a semantic colour's graphic tier — the faint tier meant for
 * filled areas (04 §2.3, 09 M12). Shared by the line rule (one class string) and the syntax rule
 * (all the strings of one cva/cn call, where size and colour are usually written apart).
 */
const SEMANTIC = 'critical|high|warning|info|consensus|drift|quarantine|up|down'
const GRAPHIC_FILL = new RegExp(`^(bg|fill)-(${SEMANTIC})$`)
/** Sizes small enough that the box is a mark rather than an area: up to 2 (8px) on the spacing scale. */
const MARK_SIZE = /^(h|w)-(px|0\.25|0\.5|1|\[(0\.5|1|2)px\])$|^size-(px|0\.25|0\.5|1|1\.5|2|\[[1-8]px\])$/

/** A utility without its variants (`md:hover:`, `data-[state=open]:`) and opacity modifier (`/60`). */
function bare(token: string): string {
  return token.replace(/^(?:[^\s:[\]]+:|\[[^\]]*\]:|[\w-]+-\[[^\]]*\]:)+/, '').replace(/\/\d+$/, '')
}

export function classTokens(text: string): string[] {
  return text.split(/\s+/).filter(Boolean).map(bare)
}

/** Whether a set of class tokens draws a small mark in a graphic tier: `size-1.5 rounded-full bg-drift`. */
export function isThinGraphicMark(tokens: readonly string[]): boolean {
  return tokens.some((token) => GRAPHIC_FILL.test(token)) && tokens.some((token) => MARK_SIZE.test(token))
}
