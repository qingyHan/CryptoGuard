import { ArrowsClockwiseIcon } from '@phosphor-icons/react/dist/csr/ArrowsClockwise'
import { PlusIcon } from '@phosphor-icons/react/dist/csr/Plus'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { lazy, Suspense, useState } from 'react'

import {
  symbolAddressOf,
  symbolSearchOf,
  type Candidate,
  type SymbolAddress,
  type SymbolConfig,
  type SymbolSearch,
  type SymbolView,
} from '@/domains/symbols'
import { formatNumber } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { Button, Caveat, ConfirmDialog, Notice, PageHeader, Panel } from '@/shared/ui'

import { CandidatesView } from './CandidatesView'
import { ConfiguredView } from './ConfiguredView'
import type { Editing } from './SymbolDialogs'
import { useSymbolActions } from './use-symbol-actions'
import { useSymbols } from './use-symbols'

const SymbolDialog = lazy(() => import('./SymbolDialogs').then((module) => ({ default: module.SymbolDialog })))
const ImportDialog = lazy(() => import('./SymbolDialogs').then((module) => ({ default: module.ImportDialog })))
const SyncDialog = lazy(() => import('./SymbolDialogs').then((module) => ({ default: module.SyncDialog })))

/** What the address says, as text; the page reads and checks it. */
export type SymbolsAddress = SymbolSearch

export interface SymbolsPageProps {
  platform: Platform
  address: SymbolsAddress
  onAddress: (next: SymbolsAddress) => void
}

/** A change that needs the reader's word first. */
type Pending = { kind: 'remove'; configs: readonly SymbolConfig[] } | { kind: 'disable'; config: SymbolConfig }

type Open = { kind: 'edit'; editing: Editing } | { kind: 'import'; candidates: readonly Candidate[] } | { kind: 'sync' }

const countText = (value: number | undefined): string => (value === undefined ? '—' : formatNumber(value, 0))

/**
 * Pair configuration: which pairs the platform collects, and which it could add. A funnel from the
 * mapping centre's candidates to configured pairs to collected ones leads; one view lists the configured
 * pairs (switches, edits, deletions), the other the candidates (their mapping-centre switch, and import
 * after a check of each). Switching off a pair that is being collected, and deleting, ask first.
 */
export function SymbolsPage({ platform, address, onAddress }: SymbolsPageProps): React.JSX.Element {
  const view: SymbolAddress = symbolAddressOf(address)
  const reads = useSymbols(platform, view.view, view.configured, view.candidates)
  const actions = useSymbolActions(platform, reads.deniedAt)
  const [pending, setPending] = useState<Pending | undefined>(undefined)
  // The dialog last opened stays mounted once loaded; closing only hides it, so one open when the page is
  // refused closes rather than vanishes (a dialog removed while open leaves the page hidden from readers).
  const [open, setOpenDialog] = useState<Open | undefined>(undefined)
  const [visible, setVisible] = useState(false)
  const setOpen = (next: Open | undefined): void => {
    if (next !== undefined) setOpenDialog(next)
    setVisible(next !== undefined)
  }
  // Choices belong to the rows they were made on: another page, condition or view starts with none.
  const configuredKey = JSON.stringify(view.configured)
  const [selected, setSelected] = useState<{ key: string; ids: ReadonlySet<number> }>({
    key: configuredKey,
    ids: new Set(),
  })
  const candidateKey = `${JSON.stringify(view.candidates)}:${String(reads.candidates.dataUpdatedAt)}:${String(reads.candidates.isFetching)}`
  const [chosen, setChosen] = useState<{ key: string; symbols: ReadonlySet<string> }>({
    key: candidateKey,
    symbols: new Set(),
  })
  const selectedIds = selected.key === configuredKey ? selected.ids : new Set<number>()
  const chosenSymbols = chosen.key === candidateKey ? chosen.symbols : new Set<string>()

  // A refusal ends whatever was being done: dialogs close, choices go.
  if (reads.denied && (pending !== undefined || visible)) {
    setPending(undefined)
    setVisible(false)
  }

  const go = (next: Partial<SymbolAddress>): void => {
    onAddress(symbolSearchOf({ ...view, ...next }))
  }
  const recheck = (): void => {
    reads.check()
    void reads.page.refetch()
    void reads.collectable.refetch()
    void reads.missing.refetch()
    if (view.view === 'candidates') {
      void reads.candidates.refetch()
      void reads.quoteCurrencies.refetch()
    }
  }
  const toggle = (config: SymbolConfig, isActive: boolean): void => {
    // Switching off a pair that is being collected stops its data: ask first.
    if (!isActive && config.collectEnabled === true) setPending({ kind: 'disable', config })
    else actions.toggle(config, isActive)
  }
  const confirm = async (): Promise<void> => {
    if (pending === undefined || reads.denied) return
    if (pending.kind === 'disable') {
      actions.toggle(pending.config, false)
    } else if (await actions.remove(pending.configs)) {
      const removed = new Set(pending.configs.map((config) => config.id))
      setSelected({ key: configuredKey, ids: new Set([...selectedIds].filter((id) => !removed.has(id))) })
    }
    setPending(undefined)
  }
  const missing = reads.missing.data
  const funnel: { view: SymbolView | undefined; label: string; value: string; note: string }[] = [
    { view: 'candidates', label: '映射中心候选', value: countText(missing?.length), note: '未入池，可导入' },
    {
      view: 'configured',
      label: '已入池',
      value: countText(reads.page.data?.total),
      // The count is the list's, so it follows the list's conditions; say so when there are any.
      note:
        view.configured.keyword === undefined && view.configured.status === undefined
          ? '已配置的交易对'
          : '符合当前筛选的已配置交易对',
    },
    { view: undefined, label: '采集中', value: countText(reads.collectable.data), note: '已启用且开启采集' },
  ]

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="交易对管理"
        actions={
          reads.denied ? (
            <Button size="sm" disabled={reads.page.isFetching} onClick={recheck}>
              重新检查权限
            </Button>
          ) : (
            <>
              <Button
                size="sm"
                variant="ghost"
                disabled={actions.busy}
                onClick={() => {
                  setOpen({ kind: 'sync' })
                }}
              >
                <ArrowsClockwiseIcon size={14} aria-hidden="true" />
                同步目录
              </Button>
              <Button
                size="sm"
                variant="primary"
                disabled={actions.busy}
                onClick={() => {
                  setOpen({ kind: 'edit', editing: { kind: 'add' } })
                }}
              >
                <PlusIcon size={14} aria-hidden="true" />
                新增交易对
              </Button>
            </>
          )
        }
      />
      {reads.denied ? (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="当前账号无权管理交易对">
          交易对配置、候选与目录同步都只对管理员开放。权限调整后点「重新检查权限」。
        </Notice>
      ) : (
        <>
          <nav aria-label="交易对漏斗" className="grid grid-cols-3 gap-2 sm:gap-3">
            {funnel.map((step) => {
              const current = step.view === view.view
              const body = (
                <>
                  <span className="text-xs text-text-3">{step.label}</span>
                  <span className="text-lg text-text-1 tabular sm:text-xl">{step.value}</span>
                  <span className="hidden text-xs text-text-2 sm:inline">{step.note}</span>
                </>
              )
              return step.view === undefined ? (
                <div key={step.label} className="flex flex-col gap-1 rounded-panel bg-ink-1 p-3 shadow-panel sm:p-4">
                  {body}
                </div>
              ) : (
                <button
                  key={step.label}
                  type="button"
                  aria-current={current ? 'page' : undefined}
                  onClick={() => {
                    if (step.view !== undefined) go({ view: step.view })
                  }}
                  className="flex flex-col gap-1 rounded-panel bg-ink-1 p-3 text-left shadow-panel hover:bg-ink-2 aria-[current=page]:ring-2 aria-[current=page]:ring-brand sm:p-4"
                >
                  {body}
                </button>
              )
            })}
          </nav>
          {actions.notice !== undefined && !visible && (
            <Caveat live>
              <span className={actions.notice.tone === 'ok' ? '' : 'text-warning-fg'}>{actions.notice.text}</span>
            </Caveat>
          )}
          <Panel title={view.view === 'configured' ? '已入池交易对' : '映射中心候选'} primary>
            {view.view === 'configured' ? (
              <ConfiguredView
                query={view.configured}
                onQuery={(configured) => {
                  go({ configured })
                }}
                page={reads.page.data}
                failed={reads.page.isError}
                error={reads.page.error}
                fetching={reads.page.isFetching}
                onRetry={recheck}
                selected={selectedIds}
                onSelect={(ids) => {
                  setSelected({ key: configuredKey, ids })
                }}
                switching={actions.switching}
                busy={actions.busy}
                onToggle={toggle}
                onEdit={(config) => {
                  setOpen({ kind: 'edit', editing: { kind: 'edit', config } })
                }}
                onRemove={(configs) => {
                  setPending({ kind: 'remove', configs })
                }}
              />
            ) : (
              <CandidatesView
                query={view.candidates}
                onQuery={(candidates) => {
                  go({ candidates })
                }}
                candidates={reads.candidates.data}
                fetching={reads.candidates.isFetching}
                failed={reads.candidates.isError}
                error={reads.candidates.error}
                onRetry={() => {
                  void reads.candidates.refetch()
                }}
                quoteCurrencies={reads.quoteCurrencies.data ?? []}
                selected={chosenSymbols}
                onSelect={(symbols) => {
                  setChosen({ key: candidateKey, symbols })
                }}
                switching={actions.candidateSwitching}
                busy={actions.busy}
                onToggle={actions.toggleCandidate}
                onImport={(candidates) => {
                  setOpen({ kind: 'import', candidates })
                }}
              />
            )}
          </Panel>
        </>
      )}
      <ConfirmDialog
        open={pending !== undefined}
        onOpenChange={(next) => {
          if (!next) setPending(undefined)
        }}
        title={pending?.kind === 'disable' ? `停用 ${pending.config.symbol}` : '删除交易对'}
        description={
          pending?.kind === 'disable'
            ? `停用后采集器将不再采集 ${pending.config.symbol}，相关行情、预警与分析会中断，可随时重新启用。`
            : `删除 ${pending?.configs.map((config) => config.symbol).join('、') ?? ''}（共 ${String(pending?.configs.length ?? 0)} 个），不可恢复；之后需要时可从候选重新导入。`
        }
        confirmLabel={pending?.kind === 'disable' ? '停用' : '删除'}
        pending={actions.busy}
        onConfirm={() => {
          void confirm()
        }}
      />
      {open !== undefined && (
        <Suspense fallback={null}>
          {open.kind === 'edit' && (
            <SymbolDialog
              open={visible && !reads.denied}
              platform={platform}
              editing={open.editing}
              candidates={missing ?? []}
              actions={actions}
              onClose={() => {
                setOpen(undefined)
              }}
            />
          )}
          {open.kind === 'import' && (
            <ImportDialog
              open={visible && !reads.denied}
              candidates={open.candidates}
              actions={actions}
              onClose={() => {
                setOpen(undefined)
                setChosen({ key: candidateKey, symbols: new Set() })
              }}
            />
          )}
          {open.kind === 'sync' && (
            <SyncDialog
              open={visible && !reads.denied}
              quoteCurrencies={reads.quoteCurrencies.data ?? []}
              actions={actions}
              onClose={() => {
                setOpen(undefined)
              }}
            />
          )}
        </Suspense>
      )}
    </div>
  )
}
