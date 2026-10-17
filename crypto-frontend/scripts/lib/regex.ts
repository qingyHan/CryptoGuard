/**
 * Returns a capture group that the pattern guarantees to exist. Throwing (instead of
 * defaulting to '') keeps a broken pattern from silently producing empty matches.
 */
export function group(match: RegExpMatchArray, index: number): string {
  const value = match[index]
  if (value === undefined) {
    throw new Error(`Pattern ${String(match.input?.slice(0, 40))}… has no capture group ${index}`)
  }
  return value
}

/** Position right after the match. `matchAll` and `exec` always set `index`. */
export function endOf(match: RegExpMatchArray): number {
  if (match.index === undefined) throw new Error('Match has no index; use matchAll or exec.')
  return match.index + match[0].length
}
