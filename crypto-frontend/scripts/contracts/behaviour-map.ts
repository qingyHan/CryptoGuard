/**
 * The behaviour ↔ test map of the contract gate: every numbered behaviour in section 7 of a
 * domain contract (`- **B-D7-01** …`) that is in scope must be cited by at least one test (`[B-D7-01]`
 * in a test name or comment), and a test may cite only behaviours that exist.
 *
 * A behaviour the rebuild deliberately changed carries `有意变更 → 09 M<n>` on its line, naming the
 * decision. Its tests must then say they verify the new behaviour, `[B-D7-01→M<n>]`; citing it as
 * written (`[B-D7-01]`) would claim the old behaviour is still checked, and is refused.
 */

/** A behaviour number: domain letter, page letter, the section (7) and a two-digit index. */
const NUMBER = String.raw`[A-E]-[A-Z]7-\d{2}`
const DECLARED = new RegExp(String.raw`^- \*\*(${NUMBER})\*\*(.*)$`, 'gm')
const CHANGED = /有意变更\s*→\s*09\s*(M\d+)/
const CITED = new RegExp(String.raw`\[(${NUMBER})(?:→(M\d+))?\]`, 'g')

export interface Behaviour {
  id: string
  /** The decision (09) that changed it, when the rebuild changed it on purpose. */
  changedBy: string | undefined
}

export interface Citation {
  id: string
  /** The decision a test says it verifies the new behaviour of. */
  changedBy: string | undefined
}

/** The behaviours a contract declares, in the order written. */
export function declaredBehaviours(markdown: string): Behaviour[] {
  return [...markdown.matchAll(DECLARED)].flatMap((match) => {
    const [, id, rest = ''] = match
    return id === undefined ? [] : [{ id, changedBy: CHANGED.exec(rest)?.[1] }]
  })
}

/** The behaviours a test file cites. */
export function citedBehaviours(source: string): Citation[] {
  return [...source.matchAll(CITED)].flatMap((match) => {
    const [, id, changedBy] = match
    return id === undefined ? [] : [{ id, changedBy }]
  })
}

export interface BehaviourMapInput {
  /** Every declared behaviour, from every contract. */
  declared: readonly Behaviour[]
  /** The prefixes whose behaviours are implemented and must be tested, e.g. `B-D7`. */
  scope: readonly string[]
  /** What each test file cites, by path. */
  citations: ReadonlyMap<string, readonly Citation[]>
}

const named = (citation: Citation): string =>
  citation.changedBy === undefined ? citation.id : `${citation.id}→${citation.changedBy}`

/**
 * What is wrong with the map: duplicate numbers, untested behaviours in scope, citations of nothing,
 * and citations that do not match how the contract records a change.
 */
export function checkBehaviourMap({ declared, scope, citations }: BehaviourMapInput): string[] {
  const problems: string[] = []
  const known = new Map<string, Behaviour>()
  for (const behaviour of declared) {
    if (known.has(behaviour.id)) problems.push(`${behaviour.id} is declared more than once.`)
    known.set(behaviour.id, behaviour)
  }
  for (const prefix of scope) {
    if (![...known.keys()].some((id) => id.startsWith(`${prefix}-`))) {
      problems.push(`The scope names ${prefix}, but no contract declares a behaviour under it.`)
    }
  }
  const cited = new Set<string>()
  for (const [path, list] of citations) {
    for (const citation of list) {
      const behaviour = known.get(citation.id)
      if (behaviour === undefined) {
        problems.push(`${path} cites ${named(citation)}, which no contract declares.`)
      } else if (behaviour.changedBy === undefined && citation.changedBy !== undefined) {
        problems.push(`${path} cites ${named(citation)}, but the contract records no change to ${citation.id}.`)
      } else if (behaviour.changedBy !== undefined && citation.changedBy === undefined) {
        problems.push(
          `${path} cites ${citation.id} as written, but it was changed by ${behaviour.changedBy}; a test of the new behaviour cites [${citation.id}→${behaviour.changedBy}].`,
        )
      } else if (behaviour.changedBy !== citation.changedBy) {
        problems.push(
          `${path} cites ${named(citation)}, but the contract records the change as ${String(behaviour.changedBy)}.`,
        )
      } else {
        cited.add(citation.id)
      }
    }
  }
  for (const [id, behaviour] of known) {
    const inScope = scope.some((prefix) => id.startsWith(`${prefix}-`))
    if (!inScope || cited.has(id)) continue
    problems.push(
      behaviour.changedBy === undefined
        ? `${id} is in scope but no test cites it.`
        : `${id} was changed by ${behaviour.changedBy}, but no test cites [${id}→${behaviour.changedBy}].`,
    )
  }
  return problems
}
