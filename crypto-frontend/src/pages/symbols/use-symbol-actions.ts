import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useRef, useState, type RefObject } from 'react'

import {
  symbolMutations,
  symbolQueries,
  type Candidate,
  type ImportGroup,
  type ImportOutcome,
  type SymbolConfig,
  type SymbolDraft,
  type SyncDraft,
  type SyncOutcome,
} from '@/domains/symbols'
import { isAccessDenied, refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'

/** What the last write did, said once where the reader is looking. */
interface ActionNotice {
  tone: 'ok' | 'warning'
  text: string
}

/** A write's outcome: done, or why not (undefined when the page was refused meanwhile and nothing is said). */
type Outcome<T> = { ok: true; value: T } | { ok: false; reason: string | undefined }

export interface SymbolActions {
  notice: ActionNotice | undefined
  dismissNotice: () => void
  /** A write that changes several rows is under way: the others wait. */
  busy: boolean
  /** Configured pairs whose switch is being applied, with the state asked for. */
  switching: ReadonlyMap<number, boolean>
  /** Candidates whose mapping-centre switch is being applied. */
  candidateSwitching: ReadonlySet<string>
  save: (id: number | undefined, draft: SymbolDraft) => Promise<Outcome<undefined>>
  validate: (symbol: string, quoteCurrency: string) => Promise<Outcome<undefined>>
  remove: (configs: readonly SymbolConfig[]) => Promise<boolean>
  toggle: (config: SymbolConfig, isActive: boolean) => void
  toggleCandidate: (candidate: Candidate, enabled: boolean) => void
  importMany: (groups: readonly ImportGroup[]) => Promise<Outcome<ImportOutcome>>
  sync: (draft: SyncDraft) => Promise<Outcome<SyncOutcome>>
}

const reasonOf = (action: string, error: unknown): string =>
  isAccessDenied(error) ? `${action}失败：当前账号无权执行此操作` : `${action}失败：${refusalText(error)}`

/**
 * The page's writes. After each, every read of the page is made again. If the page was refused while a
 * write was under way, its outcome is not trusted: nothing is changed and nothing is said. Switches show
 * the state asked for until the backend answers; a configured pair's switch is undone if refused, and a
 * candidate's switch is applied only once the backend confirms it. A row being switched ignores another
 * switch until its first is answered.
 */
export function useSymbolActions(platform: Platform, deniedAt: RefObject<number | undefined>): SymbolActions {
  const client = useQueryClient()
  const [notice, setNotice] = useState<ActionNotice | undefined>(undefined)
  const [switching, setSwitching] = useState<ReadonlyMap<number, boolean>>(new Map())
  const [candidateSwitching, setCandidateSwitching] = useState<ReadonlySet<string>>(new Set())
  const create = useMutation(symbolMutations.create(platform))
  const update = useMutation(symbolMutations.update(platform))
  const remove = useMutation(symbolMutations.remove(platform))
  const removeMany = useMutation(symbolMutations.removeMany(platform))
  const toggle = useMutation(symbolMutations.toggle(platform))
  const candidateStatus = useMutation(symbolMutations.candidateStatus(platform))
  const validate = useMutation(symbolMutations.validate(platform))
  const importMany = useMutation(symbolMutations.importMany(platform))
  const sync = useMutation(symbolMutations.sync(platform))
  // Two clicks in one frame both see `busy` false: the lock is taken before the first await.
  const lock = useRef(false)
  const switchLock = useRef(new Set<string>())

  const readAgain = (): void => {
    void client.invalidateQueries({ queryKey: symbolQueries.all() })
  }

  /** Runs `write` unless another is under way; untrusted when the page was refused while it ran. */
  const run = async <T>(action: string, write: () => Promise<T>): Promise<Outcome<T>> => {
    if (lock.current) return { ok: false, reason: undefined }
    lock.current = true
    const startedAt = Date.now()
    const refusedSince = (): boolean => deniedAt.current !== undefined && deniedAt.current >= startedAt
    try {
      const value = await write()
      if (refusedSince()) return { ok: false, reason: undefined }
      readAgain()
      return { ok: true, value }
    } catch (error) {
      return { ok: false, reason: refusedSince() ? undefined : reasonOf(action, error) }
    } finally {
      lock.current = false
    }
  }

  /** Switches one row, once at a time; `apply` does the write and says what happened. */
  const switchOnce = async (key: string, apply: () => Promise<void>): Promise<void> => {
    if (switchLock.current.has(key)) return
    switchLock.current.add(key)
    try {
      await apply()
    } finally {
      switchLock.current.delete(key)
    }
  }

  return {
    notice,
    dismissNotice: () => {
      setNotice(undefined)
    },
    busy: [create, update, remove, removeMany, validate, importMany, sync].some((each) => each.isPending),
    switching,
    candidateSwitching,
    save: async (id, draft) => {
      const outcome = await run(id === undefined ? '添加' : '保存', async () => {
        await (id === undefined ? create.mutateAsync(draft) : update.mutateAsync({ id, draft }))
        return undefined
      })
      // Said only once the answer is trusted: a save across a refusal says nothing.
      if (outcome.ok)
        setNotice({ tone: 'ok', text: id === undefined ? `已添加 ${draft.symbol.trim().toUpperCase()}` : '已保存' })
      return outcome
    },
    validate: async (symbol, quoteCurrency) => {
      try {
        await validate.mutateAsync({ symbol, quoteCurrency })
        return { ok: true, value: undefined }
      } catch (error) {
        return { ok: false, reason: refusalText(error) }
      }
    },
    remove: async (configs) => {
      const outcome = await run('删除', async () => {
        const [only] = configs
        await (configs.length === 1 && only !== undefined
          ? remove.mutateAsync(only.id)
          : removeMany.mutateAsync(configs.map((config) => config.id)))
      })
      if (outcome.ok) setNotice({ tone: 'ok', text: `已删除 ${String(configs.length)} 个交易对` })
      else if (outcome.reason !== undefined) setNotice({ tone: 'warning', text: outcome.reason })
      return outcome.ok
    },
    toggle: (config, isActive) => {
      void switchOnce(`config:${String(config.id)}`, async () => {
        const startedAt = Date.now()
        setSwitching((current) => new Map(current).set(config.id, isActive))
        try {
          await toggle.mutateAsync({ id: config.id, isActive })
          if (deniedAt.current !== undefined && deniedAt.current >= startedAt) return
          setNotice({ tone: 'ok', text: `${isActive ? '已启用' : '已停用'} ${config.symbol}` })
          readAgain()
        } catch (error) {
          if (deniedAt.current === undefined || deniedAt.current < startedAt)
            setNotice({ tone: 'warning', text: reasonOf(isActive ? '启用' : '停用', error) })
        } finally {
          setSwitching((current) => {
            const next = new Map(current)
            next.delete(config.id)
            return next
          })
        }
      })
    },
    toggleCandidate: (candidate, enabled) => {
      void switchOnce(`candidate:${candidate.symbol}`, async () => {
        const startedAt = Date.now()
        setCandidateSwitching((current) => new Set(current).add(candidate.symbol))
        try {
          const applied = await candidateStatus.mutateAsync({ symbol: candidate.symbol, enabled })
          if (deniedAt.current !== undefined && deniedAt.current >= startedAt) return
          setNotice({ tone: 'ok', text: `映射中心已${applied ? '启用' : '停用'} ${candidate.symbol}` })
          readAgain()
        } catch (error) {
          if (deniedAt.current === undefined || deniedAt.current < startedAt)
            setNotice({ tone: 'warning', text: reasonOf(enabled ? '启用候选' : '停用候选', error) })
        } finally {
          setCandidateSwitching((current) => {
            const next = new Set(current)
            next.delete(candidate.symbol)
            return next
          })
        }
      })
    },
    importMany: (groups) => run('导入', () => importMany.mutateAsync(groups)),
    sync: (draft) => run('同步目录', () => sync.mutateAsync(draft)),
  }
}
