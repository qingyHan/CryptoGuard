import { CopyIcon } from '@phosphor-icons/react/dist/csr/Copy'
import { InfoIcon } from '@phosphor-icons/react/dist/csr/Info'
import { PlusIcon } from '@phosphor-icons/react/dist/csr/Plus'
import { useQuery } from '@tanstack/react-query'
import { useNavigate } from '@tanstack/react-router'
import { useState } from 'react'

import {
  executionQueries,
  holdingOf,
  newPaperDraft,
  paperAccountOf,
  ResultView,
  type BarSignal,
  type PaperDraft,
  type PaperSnapshot,
  RunTagList,
} from '@/domains/execution'
import { COINS, marketQueries } from '@/domains/market'
import { useNow } from '@/shared/lib/clock'
import { ApiError, failureText, useRefusal } from '@/shared/lib/errors'
import { formatAge, formatNumber } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import {
  Badge,
  Button,
  ConfirmDialog,
  Delta,
  ErrorState,
  IconButton,
  KeyValueList,
  Notice,
  PageHeader,
  Panel,
  SegmentedControl,
  Select,
  TextField,
} from '@/shared/ui'

import { AccountForm } from './AccountForm'
import { FeedProgress } from './FeedProgress'
import { usePaper } from './use-paper'

/** What the address says, as text; the page reads and checks it. */
export interface PaperAddress {
  accountId?: string | undefined
}

export interface PaperPageProps {
  platform: Platform
  address: PaperAddress
  onAddress: (next: PaperAddress) => void
}

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})
const SHORT_TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})
const usd = (value: number | undefined): string => (value === undefined ? '未提供' : `$${formatNumber(value)}`)

/** How old the bar was when it was fed: milliseconds, seconds, then minutes. */
function freshnessText(ms: number | undefined): string {
  if (ms === undefined) return '—'
  if (ms < 1_000) return `${String(Math.round(ms))} ms`
  if (ms < 60_000) return `${(ms / 1_000).toFixed(1)} 秒`
  return `${String(Math.round(ms / 60_000))} 分钟`
}

/** Signal sources the backend sets for a strategy account; others are shown as they come. */
const SOURCE_TEXT: Readonly<Record<string, string>> = {
  STRATEGY: '策略（按最近 K 线计算）',
  STRATEGY_UNAVAILABLE: '策略信号不可用：K 线不足或没有 K 线，本 Bar 观望',
}

/** The account's settings as the backend answers them; one it leaves out is said to be missing. */
function settingsText(snapshot: PaperSnapshot): string {
  const fee = snapshot.feeRate === undefined ? '未提供' : `${formatNumber(snapshot.feeRate * 100)}%`
  const slippage = snapshot.slippageBps === undefined ? '未提供' : `${String(snapshot.slippageBps)} bps`
  const position = snapshot.positionSize === undefined ? '未提供' : `${formatNumber(snapshot.positionSize * 100)}%`
  return `${fee} · ${slippage} · ${position}`
}

const MODE_TEXT: Readonly<Record<string, string>> = {
  REALTIME: '实时模式（后端自动推进）',
  MANUAL_DEBUG: '调试模式（只认手动写入）',
}

function AccountCode({ accountId }: { accountId: string }): React.JSX.Element {
  const [copied, setCopied] = useState<'idle' | 'copied' | 'failed'>('idle')
  const copy = async (): Promise<void> => {
    try {
      await navigator.clipboard.writeText(accountId)
      setCopied('copied')
    } catch {
      setCopied('failed')
    }
  }
  return (
    <span className="inline-flex items-center gap-1 text-xs text-text-2">
      <span className="font-mono" title={accountId}>
        Account {copied === 'failed' ? accountId : accountId.slice(0, 12)}
      </span>
      <IconButton size="sm" label="复制账户 ID" onClick={() => void copy()}>
        <CopyIcon size={14} aria-hidden="true" />
      </IconButton>
      {copied !== 'idle' && (
        <output className="text-text-3">{copied === 'copied' ? '已复制' : '无法自动复制，请手动选择'}</output>
      )}
    </span>
  )
}

/** A price written by hand: a number above 0. */
const validPrice = (text: string): boolean => text.trim() !== '' && Number.isFinite(Number(text)) && Number(text) > 0

/** A debug bar's prices start at the latest fill's price; without a fill they are left to be typed. */
function DebugForm({
  disabled,
  lastPrice,
  onWrite,
}: {
  disabled: boolean
  lastPrice: number | undefined
  onWrite: (bar: { open: number; close: number; signal: BarSignal }) => void
}): React.JSX.Element {
  const start = lastPrice === undefined ? '' : String(lastPrice)
  const [open, setOpen] = useState(start)
  const [close, setClose] = useState(start)
  const [signal, setSignal] = useState<BarSignal>('HOLD')
  const ready = validPrice(open) && validPrice(close)
  return (
    <form
      noValidate
      onSubmit={(event) => {
        event.preventDefault()
        if (ready) onWrite({ open: Number(open), close: Number(close), signal })
      }}
      className="flex flex-col gap-3"
    >
      <div className="grid grid-cols-2 gap-2">
        <TextField
          label="开盘价"
          inputMode="decimal"
          value={open}
          error={validPrice(open) ? undefined : '请填写大于 0 的价格'}
          onChange={(event) => {
            setOpen(event.target.value)
          }}
        />
        <TextField
          label="收盘价"
          inputMode="decimal"
          value={close}
          error={validPrice(close) ? undefined : '请填写大于 0 的价格'}
          onChange={(event) => {
            setClose(event.target.value)
          }}
        />
      </div>
      <SegmentedControl
        label="信号"
        name="paper-debug-signal"
        value={signal}
        options={[
          { value: 'BUY', label: '买入' },
          { value: 'HOLD', label: '观望' },
          { value: 'SELL', label: '卖出' },
        ]}
        onChange={(value) => {
          setSignal(value === 'BUY' || value === 'SELL' ? value : 'HOLD')
        }}
      />
      <Button type="submit" disabled={disabled || !ready}>
        写入 Bar
      </Button>
    </form>
  )
}

/**
 * Paper trading: how an account runs on live bars, what it holds, and how it has done. The account is
 * in the address; the reader picks it from the accounts the backend lists for them. A stopped account
 * is read-only, and a deleted one leaves the list. What the backend cannot do is said where it matters:
 * no strategy signal, and bars it ignores without a word. The return and final capital are the
 * backend's: measured on the account's own initial cash and on the equity while holding.
 */
export function PaperPage({ platform, address, onAddress }: PaperPageProps): React.JSX.Element {
  const navigate = useNavigate()
  const now = useNow()
  const accountId = paperAccountOf(address.accountId)
  const paper = usePaper(platform, accountId)
  const accounts = useQuery(executionQueries.paperAccounts(platform))
  const watchlist = useQuery(marketQueries.watchlist(platform))
  const [creating, setCreating] = useState(false)
  const [debugging, setDebugging] = useState(false)
  const [confirmDebug, setConfirmDebug] = useState(false)
  const [confirmStop, setConfirmStop] = useState(false)
  const [confirmDelete, setConfirmDelete] = useState(false)
  // A refusal hides the account, and keeps it hidden through later failures until a read succeeds.
  const refused = useRefusal(paper.read)
  const snapshot = !refused && paper.read.data?.accountId === accountId ? paper.read.data : undefined

  const rows = accounts.data?.rows ?? []
  const listed = accounts.data?.total
  const pairs = watchlist.data?.available.map((pair) => pair.symbol) ?? COINS.map((coin) => coin.symbol)
  const [initial, setInitial] = useState<PaperDraft>(() => newPaperDraft())
  const holding = snapshot === undefined ? undefined : holdingOf(snapshot.result, snapshot.initialCash)
  const stopped = snapshot?.status === 'stopped'
  const auto = snapshot?.feedMode === 'REALTIME' && !stopped

  const remove = async (): Promise<void> => {
    if (!(await paper.remove())) return
    setDebugging(false)
    onAddress({ accountId: undefined })
  }

  const start = async (draft: PaperDraft): Promise<void> => {
    const started: PaperSnapshot | undefined = await paper.start(draft)
    if (started === undefined) return
    setCreating(false)
    setDebugging(false)
    onAddress({ accountId: started.accountId })
  }

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="模拟盘"
        actions={
          <Button
            variant="primary"
            disabled={paper.busy}
            onClick={() => {
              setInitial(newPaperDraft(snapshot))
              setCreating(true)
            }}
          >
            <PlusIcon size={16} aria-hidden="true" />
            新建账户
          </Button>
        }
      />
      <Notice tone="neutral" icon={<InfoIcon size={16} />} title="只读模拟">
        不会发送真实交易指令。策略账户的信号由后端按账户策略在最近 K
        线上计算（与回测同一实现）；手动信号账户在实时喂数时观望，只有调试模式手动写入的买卖会成交。
      </Notice>

      <section aria-label="账户" className="flex flex-wrap items-end gap-3">
        <label className="flex flex-col gap-1.5 text-sm text-text-2">
          我的账户
          <Select
            className="min-w-56"
            value={accountId ?? ''}
            disabled={paper.busy}
            onChange={(event) => {
              setDebugging(false)
              onAddress({ accountId: event.target.value === '' ? undefined : event.target.value })
            }}
          >
            <option value="">
              {accounts.data === undefined ? '选择账户' : rows.length === 0 ? '还没有' : '选择账户'}
            </option>
            {rows.map((each) => (
              <option key={each.accountId} value={each.accountId}>
                {each.accountId.slice(0, 12)} · {each.symbol ?? '—'} · {each.strategyType ?? '—'}
                {each.status === 'stopped' ? ' · 已停止' : ''}
                {each.updatedAt === undefined ? '' : ` · ${SHORT_TIME.format(each.updatedAt)}`}
              </option>
            ))}
            {accountId !== undefined && !rows.some((each) => each.accountId === accountId) && (
              <option value={accountId}>{accountId.slice(0, 12)} · 不在我的账户中</option>
            )}
          </Select>
        </label>
        {accounts.isError ? (
          <p className="flex flex-wrap items-center gap-2 text-xs text-warning-fg">
            账户列表读取失败：{failureText(accounts.error)}。仍可按地址打开账户。
            <Button size="sm" variant="ghost" disabled={accounts.isFetching} onClick={() => void accounts.refetch()}>
              重试
            </Button>
          </p>
        ) : accounts.data === undefined ? (
          <p aria-busy="true" className="text-xs text-text-3">
            账户列表读取中…
          </p>
        ) : listed !== undefined && listed > rows.length ? (
          <p className="text-xs text-text-3">
            共 {listed} 个账户，这里列出最近更新的 {rows.length} 个；其余可按地址打开。
          </p>
        ) : null}
      </section>

      {accountId === undefined ? (
        <Panel title="模拟盘绩效">
          <p className="text-sm text-text-3">
            还没有打开账户。新建一个，或在策略回测的结果里点「在模拟盘中继续观察」。
          </p>
        </Panel>
      ) : snapshot === undefined ? (
        <Panel title="模拟盘绩效">
          {refused ? (
            <div className="flex flex-wrap items-center gap-3">
              <p className="text-sm text-text-2">当前账号无权查看该账户，喂数与刷新都不可用。</p>
              <Button size="sm" disabled={paper.read.isFetching} onClick={() => void paper.read.refetch()}>
                重新检查权限
              </Button>
            </div>
          ) : paper.read.isError ? (
            paper.read.error instanceof ApiError && paper.read.error.kind === 'not-found' ? (
              <p className="text-sm text-text-2">
                找不到账户 {accountId.slice(0, 12)}：它不存在，或不属于当前账号。可以新建一个账户。
              </p>
            ) : (
              <ErrorState
                title="账户读取失败"
                onRetry={() => void paper.read.refetch()}
                retrying={paper.read.isFetching}
              >
                {failureText(paper.read.error)}。可重试，或直接新建账户。
              </ErrorState>
            )
          ) : (
            <p aria-busy="true" className="text-sm text-text-3">
              正在读取账户 {accountId.slice(0, 12)}…
            </p>
          )}
        </Panel>
      ) : (
        <div className="grid items-start gap-6 xl:grid-cols-[22rem_minmax(0,1fr)]">
          {paper.read.isError && (
            <p className="flex flex-wrap items-center gap-2 text-sm text-warning-fg xl:col-span-2">
              最近一次读取失败，显示的是 {formatAge(paper.read.dataUpdatedAt, now)}读到的账户。
              {failureText(paper.read.error)}
              <Button
                size="sm"
                variant="ghost"
                disabled={paper.read.isFetching}
                onClick={() => void paper.read.refetch()}
              >
                重试
              </Button>
            </p>
          )}
          <div className="flex flex-col gap-4">
            <Panel
              title="实时喂数状态"
              primary
              tools={
                <span className="inline-flex items-center gap-2">
                  {stopped && <Badge>已停止</Badge>}
                  <AccountCode accountId={snapshot.accountId} />
                </span>
              }
            >
              <div className="flex flex-col gap-4">
                {stopped && <p className="text-sm text-text-2">账户已停止：只读，不再接受喂数，后端也不再自动推进。</p>}
                <KeyValueList
                  items={[
                    { key: '交易对 · 策略标签', value: `${snapshot.symbol ?? '—'} · ${snapshot.strategyType ?? '—'}` },
                    {
                      key: '模式',
                      value:
                        snapshot.feedMode === undefined
                          ? '尚未喂数'
                          : (MODE_TEXT[snapshot.feedMode] ?? snapshot.feedMode),
                    },
                    { key: '周期', value: snapshot.interval ?? '—' },
                    { key: '手续费率 · 滑点 · 仓位', value: settingsText(snapshot) },
                    {
                      key: '最新 Bar',
                      value:
                        snapshot.lastBarAt === undefined
                          ? '尚无'
                          : `${TIME.format(snapshot.lastBarAt)}（${formatAge(snapshot.lastBarAt, now)}）`,
                    },
                    { key: '数据新鲜度', value: `${freshnessText(snapshot.freshnessMs)}（喂入时）` },
                    { key: '信号', value: snapshot.signal ?? '—' },
                    {
                      key: '信号来源',
                      value:
                        snapshot.signalSource === undefined
                          ? '—'
                          : (SOURCE_TEXT[snapshot.signalSource] ?? snapshot.signalSource),
                    },
                    { key: '行情来源', value: snapshot.dataSource ?? '—' },
                  ]}
                />
                {snapshot.feedProgress !== undefined && (
                  <FeedProgress progress={snapshot.feedProgress} realtime={snapshot.feedMode === 'REALTIME'} />
                )}
                {auto && snapshot.updatedAt !== undefined && (
                  <p className="text-xs text-text-3">
                    后端按配置自动推进；本页每 60 秒只读刷新一次，上次更新 {formatAge(snapshot.updatedAt, now)}。
                  </p>
                )}
                <div className="flex flex-wrap gap-2">
                  <Button size="sm" disabled={paper.read.isFetching} onClick={() => void paper.read.refetch()}>
                    刷新（只读）
                  </Button>
                  <Button size="sm" variant="primary" disabled={paper.busy || stopped} onClick={paper.feedRealtime}>
                    拉取最新实时 Bar
                  </Button>
                  {!debugging && !stopped && (
                    <Button
                      size="sm"
                      variant="ghost"
                      disabled={paper.busy}
                      onClick={() => {
                        if (auto) setConfirmDebug(true)
                        else setDebugging(true)
                      }}
                    >
                      写入调试 Bar…
                    </Button>
                  )}
                  {!stopped && (
                    <Button
                      size="sm"
                      variant="ghost"
                      disabled={paper.busy}
                      onClick={() => {
                        setConfirmStop(true)
                      }}
                    >
                      停止账户…
                    </Button>
                  )}
                  <Button
                    size="sm"
                    variant="ghost"
                    disabled={paper.busy}
                    onClick={() => {
                      setConfirmDelete(true)
                    }}
                  >
                    删除账户…
                  </Button>
                </div>
                {paper.outcome !== undefined && (
                  <output
                    className={paper.outcome.tone === 'warning' ? 'text-sm text-warning-fg' : 'text-sm text-text-2'}
                  >
                    {paper.outcome.text}
                  </output>
                )}
                {debugging && !stopped && (
                  <section aria-label="调试写入" className="flex flex-col gap-2 border-t border-rule pt-3">
                    <p className="text-xs text-text-3">
                      Bar
                      时间取点击时刻，写入后退出自动推进。调试时间不符合周期边界时，实时恢复会受阻；请使用新账户继续实时观察。
                    </p>
                    <DebugForm
                      disabled={paper.busy}
                      lastPrice={snapshot.result.fills.findLast((fill) => fill.price !== undefined)?.price}
                      onWrite={paper.feedDebug}
                    />
                  </section>
                )}
              </div>
            </Panel>

            {snapshot.source !== undefined && (
              <aside
                aria-label="来源回测"
                className="flex flex-col gap-2 rounded-panel border border-rule bg-ink-1 px-5 py-4 text-sm"
              >
                <p className="font-semibold text-text-1">来源回测 {snapshot.source.runId.slice(0, 12)}</p>
                <p className="text-text-2">
                  策略 {snapshot.strategyType ?? '—'} · {snapshot.symbol ?? '—'} · {snapshot.interval ?? '—'}
                </p>
                <p className="wrap-anywhere text-text-2">
                  数据版本 {snapshot.source.dataVersion ?? 'UNKNOWN'} · 代码版本{' '}
                  {snapshot.source.codeVersion ?? '未提供'}
                </p>
                <RunTagList platform={platform} runId={snapshot.source.runId} />
                <p role="note" className="text-xs text-text-2">
                  仅模拟；历史回测不代表未来表现；不会发送真实交易指令。
                </p>
                <Button
                  size="sm"
                  variant="ghost"
                  onClick={() => {
                    void navigate({ to: '/backtest', search: { run: snapshot.source?.runId } })
                  }}
                >
                  打开来源回测
                </Button>
              </aside>
            )}
          </div>

          <div className="flex min-w-0 flex-col gap-6">
            <ResultView
              title="模拟盘绩效"
              result={snapshot.result}
              initialCash={snapshot.initialCash}
              openPosition="仍持有的仓位未平，不计入回合"
              caveat={
                holding === undefined ? undefined : (
                  <section aria-label="当前持仓" className="rounded-control bg-ink-2 px-4 py-3">
                    <KeyValueList
                      items={[
                        { key: '持仓市值', value: usd(holding.value) },
                        { key: '现金', value: usd(holding.cash) },
                        { key: '持仓成本（含手续费）', value: usd(holding.cost) },
                        {
                          key: '浮动盈亏',
                          value:
                            holding.cost === undefined ? (
                              '未提供'
                            ) : (
                              <Delta value={holding.value - holding.cost} unit=" USD" />
                            ),
                        },
                      ]}
                    />
                  </section>
                )
              }
            />
          </div>
        </div>
      )}

      <AccountForm
        open={creating}
        initial={initial}
        pairs={pairs}
        pending={paper.busy}
        failure={paper.startFailure}
        onClose={() => {
          setCreating(false)
        }}
        onStart={(draft) => void start(draft)}
      />
      <ConfirmDialog
        open={confirmDebug}
        onOpenChange={setConfirmDebug}
        title="切换到调试写入"
        description="写入调试 Bar 会让该账户退出自动喂数（后台约每分钟一次的推进停止），之后时间更早的实时 Bar 都会被跳过。"
        confirmLabel="继续写入调试 Bar"
        onConfirm={() => {
          setConfirmDebug(false)
          setDebugging(true)
        }}
      />
      <ConfirmDialog
        open={confirmStop}
        onOpenChange={setConfirmStop}
        title="停止账户"
        description="停止后账户只读：不再接受喂数，后端也不再自动推进；绩效与成交保留可查。停止不能撤销。"
        confirmLabel="停止账户"
        onConfirm={() => {
          setConfirmStop(false)
          setDebugging(false)
          paper.stop()
        }}
      />
      <ConfirmDialog
        open={confirmDelete}
        onOpenChange={setConfirmDelete}
        title="删除账户"
        description="删除后账户从列表中移除，按地址也无法再打开；从同一回测也不能再建账户。删除不能撤销。"
        confirmLabel="删除账户"
        onConfirm={() => {
          setConfirmDelete(false)
          void remove()
        }}
      />
    </div>
  )
}
