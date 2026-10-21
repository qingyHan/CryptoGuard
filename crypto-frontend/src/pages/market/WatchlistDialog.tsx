import { ArrowDownIcon } from '@phosphor-icons/react/dist/csr/ArrowDown'
import { ArrowUpIcon } from '@phosphor-icons/react/dist/csr/ArrowUp'
import { PlusIcon } from '@phosphor-icons/react/dist/csr/Plus'
import { XIcon } from '@phosphor-icons/react/dist/csr/X'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'

import { marketMutations, marketQueries, partsOf, type WatchablePair, type Watchlist } from '@/domains/market'
import { refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { Button, Dialog, IconButton, SegmentedControl, TextField } from '@/shared/ui'

const AUTO = 'auto'

const nameOf = (symbol: string): string => {
  const { base, quote } = partsOf(symbol)
  return `${base}/${quote}`
}

/** `list` with the item at `index` moved by `step` places; unchanged when that leaves its bounds. */
function moved(list: readonly string[], index: number, step: -1 | 1): string[] {
  const target = index + step
  if (target < 0 || target >= list.length) return [...list]
  const next = [...list]
  const [item] = next.splice(index, 1)
  if (item !== undefined) next.splice(target, 0, item)
  return next
}

export interface WatchlistDialogProps {
  platform: Platform
  open: boolean
  /** Called once the dialog has nothing left to undo. */
  onClose: () => void
  watchlist: Watchlist
  onSaved: (followed: readonly string[]) => void
}

/**
 * Edits the followed pairs as one change: a draft that nothing outside sees until it is saved. A pair
 * typed by code is checked by the backend, which follows it at once; so cancelling after such an add
 * (with the button, Escape or the backdrop) writes the original list back, and saving writes the draft,
 * whole and in its order. The page mounts a fresh dialog for each opening.
 */
export function WatchlistDialog({
  platform,
  open,
  onClose,
  watchlist,
  onSaved,
}: WatchlistDialogProps): React.JSX.Element {
  const client = useQueryClient()
  const [draft, setDraft] = useState<readonly string[]>(watchlist.selected)
  const [extra, setExtra] = useState<readonly WatchablePair[]>([])
  const [typedIn, setTypedIn] = useState<readonly string[]>([])
  // Pairs added by code are followed by the backend at once; until a save or an undo settles them, the
  // dialog owes the original list back, even if the page goes away (the browser's back button).
  const owed = useRef(false)
  const [code, setCode] = useState('')
  const [quote, setQuote] = useState<string>(AUTO)
  const [message, setMessage] = useState<string | undefined>(undefined)
  const quotes = useQuery(marketQueries.quoteCurrencies(platform))
  const save = useMutation(marketMutations.saveWatchlist(platform))
  const addCustom = useMutation(marketMutations.addCustomPair(platform))
  const busy = save.isPending || addCustom.isPending
  const full = draft.length >= watchlist.maxSelectable
  const pairs = [...watchlist.available, ...extra]
  const addable = pairs.filter((pair) => !draft.includes(pair.symbol))
  const watchlistKey = marketQueries.watchlist(platform).queryKey

  // Leaving with an add unsettled writes the original list back; the request outlives the dialog.
  const original = useRef(watchlist.selected)
  useEffect(
    () => () => {
      if (!owed.current) return
      const undo = client.getMutationCache().build(client, marketMutations.saveWatchlist(platform))
      // Whether the undo lands or not, the page then shows what the backend holds.
      const refresh = (): Promise<void> =>
        client.invalidateQueries({ queryKey: marketQueries.watchlist(platform).queryKey })
      void undo.execute(original.current).then(refresh, refresh)
    },
    [client, platform],
  )

  const saveDraft = (): void => {
    setMessage(undefined)
    save.mutate(draft, {
      onSuccess: (followed) => {
        owed.current = false
        client.setQueryData(watchlistKey, { ...watchlist, selected: followed, available: pairs })
        void client.invalidateQueries({ queryKey: watchlistKey })
        onSaved(followed)
        onClose()
      },
      onError: (error) => {
        setMessage(`没有保存：${refusalText(error)}`)
      },
    })
  }

  const cancel = (): void => {
    if (busy) return
    if (typedIn.length === 0) {
      onClose()
      return
    }
    setMessage(undefined)
    save.mutate(watchlist.selected, {
      onSuccess: () => {
        owed.current = false
        void client.invalidateQueries({ queryKey: watchlistKey })
        onClose()
      },
      onError: (error) => {
        setMessage(
          `没能撤销刚加入的 ${typedIn.map(nameOf).join('、')}：${refusalText(error)}。可以再取消一次，或保存当前的修改。`,
        )
      },
    })
  }

  const addTyped = (): void => {
    const text = code.trim()
    if (text === '') {
      setMessage('请输入交易对代码，例如 BTCUSDT。')
      return
    }
    setMessage(undefined)
    addCustom.mutate(
      { symbol: text, quote: quote === AUTO ? undefined : quote },
      {
        onSuccess: ({ symbol }) => {
          const { base, quote: currency } = partsOf(symbol)
          if (!pairs.some((pair) => pair.symbol === symbol)) {
            setExtra((current) => [...current, { symbol, name: symbol, base, quote: currency }])
          }
          if (!watchlist.selected.includes(symbol)) {
            owed.current = true
            setTypedIn((current) => [...current, symbol])
          }
          setDraft((current) => (current.includes(symbol) ? current : [...current, symbol]))
          setCode('')
          setMessage(`已校验并加入 ${nameOf(symbol)}，保存后生效。`)
        },
        onError: (error) => {
          setMessage(`没有加入：${refusalText(error)}`)
        },
      },
    )
  }

  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) cancel()
      }}
      title="管理自选"
      width="md"
    >
      <div className="flex flex-col gap-5 p-6">
        <p className="text-sm text-text-2">
          保存后生效；取消会撤销这次的全部改动，包括按代码加入的交易对。最多 {watchlist.maxSelectable} 个。
        </p>
        <section aria-labelledby="watchlist-selected" className="flex flex-col gap-2">
          <h3 id="watchlist-selected" className="text-sm font-semibold text-text-1">
            已选{' '}
            <span className="font-normal text-text-3 tabular">{`${String(draft.length)} / ${String(watchlist.maxSelectable)}`}</span>
          </h3>
          {draft.length === 0 ? (
            <p className="text-sm text-text-3">至少保留一个交易对才能保存。</p>
          ) : (
            <ol className="flex flex-col gap-1">
              {draft.map((symbol, index) => (
                <li key={symbol} className="flex items-center gap-2 rounded-control bg-ink-2 py-1 pr-1 pl-3">
                  <span className="flex-1 text-sm font-medium text-text-1">{nameOf(symbol)}</span>
                  <IconButton
                    size="sm"
                    label={`上移 ${nameOf(symbol)}`}
                    disabled={index === 0 || busy}
                    onClick={() => {
                      setDraft((current) => moved(current, index, -1))
                    }}
                  >
                    <ArrowUpIcon size={14} aria-hidden="true" />
                  </IconButton>
                  <IconButton
                    size="sm"
                    label={`下移 ${nameOf(symbol)}`}
                    disabled={index === draft.length - 1 || busy}
                    onClick={() => {
                      setDraft((current) => moved(current, index, 1))
                    }}
                  >
                    <ArrowDownIcon size={14} aria-hidden="true" />
                  </IconButton>
                  <IconButton
                    size="sm"
                    label={`移除 ${nameOf(symbol)}`}
                    disabled={busy}
                    onClick={() => {
                      setDraft((current) => current.filter((each) => each !== symbol))
                    }}
                  >
                    <XIcon size={14} aria-hidden="true" />
                  </IconButton>
                </li>
              ))}
            </ol>
          )}
        </section>
        {addable.length > 0 && (
          <section aria-labelledby="watchlist-addable" className="flex flex-col gap-2">
            <h3 id="watchlist-addable" className="text-sm font-semibold text-text-1">
              可添加
            </h3>
            <ul className="flex flex-wrap gap-2">
              {addable.map((pair) => (
                <li key={pair.symbol}>
                  <Button
                    variant="secondary"
                    size="sm"
                    disabled={full || busy}
                    aria-label={`加入 ${nameOf(pair.symbol)}`}
                    onClick={() => {
                      setDraft((current) => [...current, pair.symbol])
                    }}
                  >
                    <PlusIcon size={12} aria-hidden="true" />
                    {pair.name === pair.symbol ? nameOf(pair.symbol) : pair.name}
                  </Button>
                </li>
              ))}
            </ul>
          </section>
        )}
        <section aria-labelledby="watchlist-custom" className="flex flex-col gap-3">
          <h3 id="watchlist-custom" className="text-sm font-semibold text-text-1">
            按代码添加
          </h3>
          {quotes.data !== undefined && (
            <SegmentedControl
              label="计价币"
              name="watchlist-quote"
              value={quote}
              options={[
                { value: AUTO, label: '自动识别' },
                ...quotes.data.map((each) => ({ value: each, label: each })),
              ]}
              onChange={setQuote}
            />
          )}
          <form
            className="flex flex-wrap items-end gap-2"
            onSubmit={(event) => {
              event.preventDefault()
              addTyped()
            }}
          >
            <TextField
              label="交易对代码"
              placeholder="BTCUSDT、ETH-BTC"
              value={code}
              disabled={busy || full}
              onChange={(event) => {
                setCode(event.target.value)
              }}
            />
            <Button type="submit" variant="secondary" disabled={busy || full}>
              {addCustom.isPending ? '校验中…' : '校验并加入'}
            </Button>
          </form>
          {full && <p className="text-xs text-text-3">已达上限，先移除一个再添加。</p>}
        </section>
        <output aria-live="polite" className="min-h-5 text-sm text-text-2">
          {message}
        </output>
        <div className="flex justify-end gap-2">
          <Button variant="ghost" disabled={busy} onClick={cancel}>
            取消
          </Button>
          <Button variant="primary" disabled={busy || draft.length === 0} onClick={saveDraft}>
            {save.isPending ? '保存中…' : '保存'}
          </Button>
        </div>
      </div>
    </Dialog>
  )
}
