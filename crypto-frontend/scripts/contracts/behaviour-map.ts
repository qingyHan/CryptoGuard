/**
 * The behaviour ↔ test map of the contract gate: every numbered behaviour in section 7 of a
 * domain contract (`- **B-D7-01** …`) that is in scope must be cited by at least one test (`[B-D7-01]`
 * in a test name or comment), and a test may cite only behaviours that exist.
 */

/** A behaviour number: domain letter, page letter, the section (7) and a two-digit index. */
const NUMBER = String.raw`[A-E]-[A-Z]7-\d{2}`
const DECLARED = new RegExp(String.raw`^- \*\*(${NUMBER})\*\*`, 'gm')
const CITED = new RegExp(String.raw`\[(${NUMBER})\]`, 'g')

/** The behaviour numbers a contract declares, in the order written. */
export function declaredBehaviours(markdown: string): string[] {
  return [...markdown.matchAll(DECLARED)].flatMap((match) => (match[1] === undefined ? [] : [match[1]]))
}

/** The behaviour numbers a test file cites. */
export function citedBehaviours(source: string): string[] {
  return [...source.matchAll(CITED)].flatMap((match) => (match[1] === undefined ? [] : [match[1]]))
}

export interface BehaviourMapInput {
  /** Every declared number, from every contract. */
  declared: readonly string[]
  /** The prefixes whose behaviours are implemented and must be tested, e.g. `B-D7`. */
  scope: readonly string[]
  /** What each test file cites, by path. */
  citations: ReadonlyMap<string, readonly string[]>
}

/** What is wrong with the map: duplicate numbers, untested behaviours in scope, citations of nothing. */
export function checkBehaviourMap({ declared, scope, citations }: BehaviourMapInput): string[] {
  const problems: string[] = []
  const known = new Set<string>()
  for (const id of declared) {
    if (known.has(id)) problems.push(`${id} is declared more than once.`)
    known.add(id)
  }
  for (const prefix of scope) {
    if (![...known].some((id) => id.startsWith(`${prefix}-`))) {
      problems.push(`The scope names ${prefix}, but no contract declares a behaviour under it.`)
    }
  }
  const cited = new Set<string>()
  for (const [path, ids] of citations) {
    for (const id of ids) {
      if (known.has(id)) cited.add(id)
      else problems.push(`${path} cites ${id}, which no contract declares.`)
    }
  }
  for (const id of known) {
    const inScope = scope.some((prefix) => id.startsWith(`${prefix}-`))
    if (inScope && !cited.has(id)) problems.push(`${id} is in scope but no test cites it.`)
  }
  return problems
}
