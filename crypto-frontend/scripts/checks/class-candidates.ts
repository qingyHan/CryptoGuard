/**
 * Class names as Tailwind sees them, for the check that every utility in the shipped stylesheet comes
 * from shipped code. Tailwind reads candidates by splitting source on whitespace and quotes,
 * so `data-[state=open]:bg-ink-2`, `[&>svg]:size-4` and `w-[calc(100%-2rem)]` are single candidates
 * and must not be cut at `=`, `>` or `(`. Comments are not code, and in CSS only `@apply` lists and `@utility` names are
 * classes: words in comments or at-rules (`@theme inline`, "4px grid") must not excuse a leaked class.
 */
import { group } from '../lib/regex.ts'

/** Candidates in TypeScript/TSX or HTML source. */
export function scriptCandidates(source: string): Set<string> {
  const withoutComments = source
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/(^|\s)\/\/[^\n]*/g, '$1')
  return new Set(withoutComments.split(/[\s"'`]+/).filter(Boolean))
}

/** Candidates in CSS source: the names after `@apply` and `@utility`. */
export function styleCandidates(css: string): Set<string> {
  const withoutComments = css.replace(/\/\*[\s\S]*?\*\//g, ' ')
  const candidates = new Set<string>()
  for (const match of withoutComments.matchAll(/@apply\s+([^;]+);/g)) {
    for (const token of group(match, 1).split(/\s+/)) if (token !== '') candidates.add(token)
  }
  for (const match of withoutComments.matchAll(/@utility\s+([\w-]+)/g)) candidates.add(group(match, 1))
  return candidates
}

/** Class selectors in a built stylesheet, unescaped: `.data-\[state\=open\]\:bg-ink-2` → `data-[state=open]:bg-ink-2`. */
export function builtClasses(css: string): Set<string> {
  // Comments (font licences), quoted strings and url(...) are not selectors.
  const selectors = css
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/url\([^)]*\)/g, '')
    .replace(/(["'])(?:\\.|(?!\1).)*\1/g, '')
  const classes = new Set<string>()
  for (const match of selectors.matchAll(/\.((?:\\.|[A-Za-z_-])(?:\\.|[\w-])*)/g)) {
    classes.add(group(match, 1).replace(/\\(.)/g, '$1'))
  }
  return classes
}
