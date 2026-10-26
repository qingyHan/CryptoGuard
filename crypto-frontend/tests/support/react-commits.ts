/**
 * Which components React actually ran, read the way React DevTools reads them: through the DevTools
 * hook, which React calls after every commit. The hook must exist before react-dom loads, so the test
 * setup imports this module first; it does nothing until a test starts watching.
 */

interface FiberLike {
  child: FiberLike | null
  sibling: FiberLike | null
  flags: number
  type: unknown
}

interface RootLike {
  current: FiberLike
}

// React marks a fiber whose component ran in this render (PerformedWork).
const PERFORMED_WORK = 1

/** The fibers of each root's last commit: a fiber still in the tree untouched is the same object. */
const lastTree = new WeakMap<RootLike, Set<FiberLike>>()
let watching: string[][] | undefined

function nameOf(type: unknown): string | undefined {
  if (typeof type === 'function') return type.name === '' ? undefined : type.name
  if (typeof type === 'object' && type !== null && 'type' in type) return nameOf(type.type)
  return undefined
}

function onCommit(root: RootLike): void {
  if (watching === undefined) return
  const previous = lastTree.get(root)
  const seen = new Set<FiberLike>()
  const ran: string[] = []
  const walk = (fiber: FiberLike | null): void => {
    for (let node = fiber; node !== null; node = node.sibling) {
      seen.add(node)
      const name = nameOf(node.type)
      // A fiber kept from the last commit was not visited; a new one ran if React marked it so.
      if (name !== undefined && previous?.has(node) !== true && (node.flags & PERFORMED_WORK) !== 0) ran.push(name)
      walk(node.child)
    }
  }
  walk(root.current)
  lastTree.set(root, seen)
  // Without the tree of the commit before, every fiber looks new: that commit says nothing.
  if (previous !== undefined) watching.push(ran)
}

Object.assign(globalThis, {
  __REACT_DEVTOOLS_GLOBAL_HOOK__: {
    isDisabled: false,
    supportsFiber: true,
    renderers: new Map(),
    inject: () => 1,
    checkDCE: () => undefined,
    onScheduleFiberRoot: () => undefined,
    onCommitFiberUnmount: () => undefined,
    onPostCommitFiberRoot: () => undefined,
    onCommitFiberRoot: (_renderer: number, root: RootLike) => {
      onCommit(root)
    },
  },
})

export interface ComponentRuns {
  /** Forgets what ran so far: what runs from now on is what `since` reports. */
  mark: () => void
  /** The components that ran since the last mark, once per run. */
  since: () => readonly string[]
  stop: () => void
}

/** Starts noting which components run in each commit. */
export function watchComponentRuns(): ComponentRuns {
  const log: string[][] = []
  watching = log
  let from = 0
  return {
    mark: () => {
      from = log.length
    },
    since: () => log.slice(from).flat(),
    stop: () => {
      if (watching === log) watching = undefined
    },
  }
}
