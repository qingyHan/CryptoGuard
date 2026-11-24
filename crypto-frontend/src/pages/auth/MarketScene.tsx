import { useQuery } from '@tanstack/react-query'
import { useEffect, useMemo, useRef, useState } from 'react'

import {
  COINS,
  exchangeOf,
  exchangeOrder,
  isPricedQuote,
  marketQueries,
  quoteReferenceLabel,
  useQuoteExpiry,
  type FusedQuote,
} from '@/domains/market'
import { formatNumber, formatSigned } from '@/shared/lib/format'
import { useMediaQuery } from '@/shared/lib/media'
import type { Platform } from '@/shared/lib/platform'

import {
  CANDLE_WINDOW,
  createMarketCanvas,
  sceneLayout,
  type MarketCanvas,
  type SceneLayout,
  type StreamSource,
} from './market-scene-canvas'

/** How long each coin is shown before the next one, until someone picks one. */
const CYCLE_MS = 9_000

interface ExchangeReading extends StreamSource {
  price: number | undefined
  trust: number | undefined
}

/** Every exchange in the snapshot, priced or isolated, in the collector's order. */
function exchangesOf(quote: FusedQuote | undefined): ExchangeReading[] {
  if (quote === undefined) return []
  const priced: ExchangeReading[] = quote.sources.map((source) => ({
    name: source.name,
    state: source.state,
    offsetBps: source.offsetBps,
    price: source.price,
    trust: source.trust,
  }))
  const isolated: ExchangeReading[] = quote.excluded.map((name) => ({
    name,
    state: 'isolated',
    offsetBps: undefined,
    price: undefined,
    trust: undefined,
  }))
  return [...priced, ...isolated].toSorted((a, b) =>
    exchangeOrder(a.name) === exchangeOrder(b.name)
      ? a.name.localeCompare(b.name)
      : exchangeOrder(a.name) - exchangeOrder(b.name),
  )
}

const STATE_TEXT: Readonly<Record<StreamSource['state'], string>> = {
  adopted: '采纳',
  'down-weighted': '降权',
  isolated: '已隔离',
}

const STATE_TONE: Readonly<Record<StreamSource['state'], string>> = {
  adopted: 'text-consensus-fg',
  'down-weighted': 'text-warning-fg',
  isolated: 'text-critical-fg',
}

/** A change's colour: up or down, and no colour when there is no change at the precision shown. */
const toneOf = (change: number): string =>
  formatSigned(change, 2) === formatSigned(0, 2) ? 'text-text-2' : change > 0 ? 'text-up-fg' : 'text-down-fg'

/** Price digits: USDT markets quote to the cent; only a coin worth less than a dollar needs more. */
const digitsFor = (price: number): number => (price >= 1 ? 2 : 5)

function ExchangeCard({
  reading,
  layout,
  index,
  onFocus,
}: {
  reading: ExchangeReading
  layout: SceneLayout
  index: number
  onFocus: (name: string | undefined) => void
}): React.JSX.Element {
  const { label, mark } = exchangeOf(reading.name)
  const centre = layout.cards[index]?.centre ?? layout.core
  const deviation = reading.offsetBps === undefined ? '无报价' : `${formatSigned(reading.offsetBps, 1)} bp`
  const state =
    reading.state === 'down-weighted' && reading.trust !== undefined
      ? `${STATE_TEXT[reading.state]} ${formatNumber(reading.trust, 2)}`
      : STATE_TEXT[reading.state]
  return (
    <li
      className={`absolute flex -translate-x-1/2 -translate-y-1/2 items-center rounded-panel bg-ink-1/90 shadow-panel backdrop-blur-sm transition-transform duration-150 ease-out hover:scale-[1.03] ${layout.narrow ? 'gap-2 px-2.5' : 'gap-3 px-3'}`}
      style={{ left: centre.x, top: centre.y, width: layout.card.width, height: layout.card.height }}
      onPointerEnter={() => {
        onFocus(reading.name)
      }}
      onPointerLeave={() => {
        onFocus(undefined)
      }}
    >
      {mark === undefined ? (
        <span
          aria-hidden="true"
          className={`grid shrink-0 place-items-center rounded-control bg-ink-2 font-bold ${layout.narrow ? 'size-6' : 'size-8'}`}
        >
          {label.charAt(0)}
        </span>
      ) : (
        <img src={mark} alt="" className={`shrink-0 rounded-control ${layout.narrow ? 'size-6' : 'size-8'}`} />
      )}
      <div className="flex min-w-0 flex-1 flex-col">
        {/* A narrow card shows the name and the deviation; its state and price stay for screen readers. */}
        <p className="flex items-center justify-between gap-2 text-sm font-semibold text-text-1">
          <span className="truncate">{label}</span>
          <span className={layout.narrow ? 'sr-only' : `text-xs font-medium ${STATE_TONE[reading.state]}`}>
            {state}
          </span>
        </p>
        <p className={layout.narrow ? 'sr-only' : 'text-sm text-text-2 tabular'}>
          {reading.price === undefined ? '—' : formatNumber(reading.price, digitsFor(reading.price))}
        </p>
        <p className={`text-xs tabular ${layout.narrow ? STATE_TONE[reading.state] : 'text-text-3'}`}>{deviation}</p>
      </div>
    </li>
  )
}

/** The fused price as it last changed, and which way, so a change can flash once. */
interface Shown {
  symbol: string
  price: number
  direction: 'up' | 'down' | undefined
  /** Counts changes, so each one restarts the flash. */
  change: number
}

function Reading({
  coin,
  change,
  quote,
  failed,
  unavailable,
  layout,
}: {
  coin: (typeof COINS)[number]
  /** The 24-hour change, from the market list. */
  change: number | undefined
  quote: FusedQuote | undefined
  failed: boolean
  unavailable: boolean
  layout: SceneLayout
}): React.JSX.Element {
  const [shown, setShown] = useState<Shown | undefined>(undefined)
  if (quote !== undefined && (shown?.symbol !== coin.symbol || shown.price !== quote.price)) {
    const same = shown?.symbol === coin.symbol
    setShown({
      symbol: coin.symbol,
      price: quote.price,
      direction: same && shown !== undefined ? (quote.price > shown.price ? 'up' : 'down') : undefined,
      change: (shown?.change ?? 0) + 1,
    })
  }
  const exchanges = exchangesOf(quote)
  const fused = exchanges.filter((reading) => reading.state !== 'isolated').length
  const isolated = exchanges.length - fused
  return (
    <section
      aria-label="融合价"
      className={`absolute flex flex-col gap-1 ${layout.narrow ? '-translate-x-1/2 items-center text-center' : '-translate-y-1/2'}`}
      style={{ left: layout.reading.x, top: layout.reading.y }}
    >
      <p className="text-sm text-text-2">
        <span className="font-semibold text-text-1">{coin.name}</span> {coin.base} / USDT
      </p>
      {quote === undefined ? (
        <p className="py-2 text-lg font-semibold text-text-2">
          {failed ? '行情暂不可用' : unavailable ? '当前暂无合格报价' : '正在读取行情…'}
        </p>
      ) : (
        <p className="relative text-display font-bold tracking-tight text-text-1 tabular">
          {shown?.direction !== undefined && (
            <span
              key={shown.change}
              aria-hidden="true"
              className={`absolute -inset-x-2 inset-y-0 animate-reading-flash rounded-control ${shown.direction === 'up' ? 'bg-up/15' : 'bg-down/15'}`}
            />
          )}
          <span className="relative">{formatNumber(quote.price, digitsFor(quote.price))}</span>
        </p>
      )}
      {quote !== undefined && <p className="text-xs text-warning-fg">{quoteReferenceLabel(quote)}</p>}
      {quote !== undefined && (
        <p className={`flex flex-wrap items-baseline gap-x-3 text-sm ${layout.narrow ? 'justify-center' : ''}`}>
          {change !== undefined && (
            <span className={`font-semibold tabular ${toneOf(change)}`}>
              {formatSigned(change, 2)}% <span className="font-normal text-text-3">24 小时</span>
            </span>
          )}
          <span className="text-text-2">
            {fused} 个交易所参与融合{isolated > 0 ? `，${String(isolated)} 个已隔离` : ''}
          </span>
        </p>
      )}
      {failed && quote === undefined && <p className="text-xs text-text-3">每 5 秒自动重试</p>}
    </section>
  )
}

/** One coin on the rail, with its own live quote. */
function CoinButton({
  platform,
  coin,
  change,
  selected,
  onPick,
}: {
  platform: Platform
  coin: (typeof COINS)[number]
  /** The 24-hour change, from the market list. */
  change: number | undefined
  selected: boolean
  onPick: () => void
}): React.JSX.Element {
  const update = useQuoteExpiry(useQuery(marketQueries.fusedPrice(platform, coin.symbol, false)).data)
  const quote = isPricedQuote(update) ? update : undefined
  return (
    <button
      type="button"
      aria-pressed={selected}
      onClick={onPick}
      className="flex shrink-0 items-center gap-2 rounded-control px-3 py-2 text-left whitespace-nowrap transition-colors duration-150 ease-out hover:bg-ink-2 aria-pressed:bg-ink-2"
    >
      <img src={coin.mark} alt="" className="size-5" />
      <span className="text-sm font-semibold text-text-1">{coin.base}</span>
      {quote !== undefined && (
        <span className="hidden text-xs text-text-2 tabular sm:inline">
          {formatNumber(quote.price, digitsFor(quote.price))}
          {quoteReferenceLabel(quote) !== undefined && ' · 参考价'}
        </span>
      )}
      {change !== undefined && (
        <span className={`hidden text-2xs font-semibold tabular md:inline ${toneOf(change)}`}>
          {formatSigned(change, 2)}%
        </span>
      )}
    </button>
  )
}

export interface MarketSceneProps {
  platform: Platform
  /** Holds the animation and the coin rotation still, e.g. while a form is open over the scene. */
  paused: boolean
}

/**
 * The sign-in page's backdrop: the live fused price of the coins the product follows, calibrated
 * from the exchanges the collector reads. Everything shown is real (the public market endpoints);
 * when the backend cannot be reached, the scene says so instead of inventing a price.
 */
export function MarketScene({ platform, paused }: MarketSceneProps): React.JSX.Element {
  const containerRef = useRef<HTMLElement>(null)
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const [size, setSize] = useState({ width: 0, height: 0 })
  const [canvas, setCanvas] = useState<MarketCanvas | undefined>(undefined)
  const [selected, setSelected] = useState(0)
  const [picked, setPicked] = useState(false)
  const [focus, setFocus] = useState<string | undefined>(undefined)
  const [railHovered, setRailHovered] = useState(false)

  const coin = COINS[selected] ?? COINS[0]
  // Each rail button reads its own coin's quote; this one shares the cache entry of the selected coin.
  const current = useQuery(marketQueries.fusedPrice(platform, coin.symbol, false))
  const update = useQuoteExpiry(current.data)
  const quote = isPricedQuote(update) ? update : undefined
  const tickers = useQuery(marketQueries.tickers(platform, false)).data
  const changeOf = (symbol: string): number | undefined => tickers?.find((each) => each.symbol === symbol)?.change24h
  const candles = useQuery(marketQueries.candles(platform, coin.symbol, CANDLE_WINDOW))
  const exchanges = useMemo(() => exchangesOf(quote), [quote])
  const layout = useMemo(() => sceneLayout(size.width, size.height, exchanges.length), [size, exchanges.length])

  useEffect(() => {
    const element = containerRef.current
    if (element === null) return undefined
    const measure = (): void => {
      const box = element.getBoundingClientRect()
      setSize((previous) =>
        previous.width === box.width && previous.height === box.height
          ? previous
          : { width: box.width, height: box.height },
      )
    }
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    return () => {
      observer.disconnect()
    }
  }, [])

  useEffect(() => {
    const element = canvasRef.current
    const context = element?.getContext('2d') ?? null
    if (element === null || context === null) return undefined
    setCanvas(createMarketCanvas(element, context))
    return () => {
      setCanvas(undefined)
    }
  }, [])

  useEffect(() => {
    canvas?.setLayout(layout)
  }, [canvas, layout])
  useEffect(() => {
    canvas?.setSources(exchanges)
  }, [canvas, exchanges])
  useEffect(() => {
    canvas?.setCandles(coin.symbol, candles.data ?? [])
  }, [canvas, coin.symbol, candles.data])
  useEffect(() => {
    canvas?.setFocus(focus)
  }, [canvas, focus])
  const price = current.data?.price
  useEffect(() => {
    if (price !== undefined) canvas?.setPrice(coin.symbol, price)
  }, [canvas, coin.symbol, price])

  // The reader's motion setting, followed while the page is open, not only as it loads.
  const reducedMotion = useMediaQuery('(prefers-reduced-motion: reduce)')
  useEffect(() => {
    canvas?.setAnimated(!reducedMotion)
  }, [canvas, reducedMotion])

  // Hundreds of particles every frame are the costliest thing on this page; nobody watches them while
  // filling in a form. Pausing keeps the scene, so it carries on where it stopped.
  useEffect(() => {
    if (canvas === undefined || reducedMotion || paused) return undefined
    let frameId = 0
    const loop = (now: number): void => {
      canvas.frame(now)
      frameId = requestAnimationFrame(loop)
    }
    frameId = requestAnimationFrame(loop)
    return () => {
      cancelAnimationFrame(frameId)
    }
  }, [canvas, paused, reducedMotion])

  // The coins take turns until someone picks one; a pointer resting on the rail holds the turn.
  useEffect(() => {
    if (paused || picked || railHovered) return undefined
    const timer = setInterval(() => {
      setSelected((index) => (index + 1) % COINS.length)
    }, CYCLE_MS)
    return () => {
      clearInterval(timer)
    }
  }, [paused, picked, railHovered])

  /**
   * The pointer lights the grid and parts the streams (canvas), and tilts the coin towards itself
   * (the --tilt-x and --tilt-y properties that turn the coin).
   */
  const follow = (event: React.PointerEvent<HTMLElement>): void => {
    const box = event.currentTarget.getBoundingClientRect()
    const at = { x: event.clientX - box.left, y: event.clientY - box.top }
    canvas?.setPointer(at)
    const reach = Math.max(layout.width, layout.height, 2) / 2
    const tiltY = Math.max(-1, Math.min(1, (at.x - layout.core.x) / reach)) * 18
    const tiltX = Math.max(-1, Math.min(1, (layout.core.y - at.y) / reach)) * 18
    event.currentTarget.style.setProperty('--tilt-x', `${tiltX.toFixed(1)}deg`)
    event.currentTarget.style.setProperty('--tilt-y', `${tiltY.toFixed(1)}deg`)
  }
  const leave = (event: React.PointerEvent<HTMLElement>): void => {
    canvas?.setPointer(undefined)
    event.currentTarget.style.setProperty('--tilt-x', '0deg')
    event.currentTarget.style.setProperty('--tilt-y', '0deg')
  }

  const coinSize = layout.ring * 1.15
  return (
    <section
      ref={containerRef}
      aria-label="实时行情"
      className="absolute inset-0"
      onPointerMove={follow}
      onPointerLeave={leave}
    >
      <canvas ref={canvasRef} aria-hidden="true" className="absolute inset-0 size-full" />
      <ul aria-label="交易所" className="contents">
        {exchanges.map((reading, index) => (
          <ExchangeCard key={reading.name} reading={reading} layout={layout} index={index} onFocus={setFocus} />
        ))}
      </ul>
      {/* Three layers, so the tilt, the float and the turn-in each move the coin without undoing the others. */}
      <div
        aria-hidden="true"
        className="pointer-events-none absolute [transform:translate(-50%,-50%)_perspective(520px)_rotateX(var(--tilt-x,0deg))_rotateY(var(--tilt-y,0deg))] transition-transform duration-300 ease-out"
        style={{ left: layout.core.x, top: layout.core.y, width: coinSize, height: coinSize }}
      >
        <div className="size-full animate-coin-float">
          <img key={coin.symbol} src={coin.mark} alt="" className="size-full animate-coin-in" />
        </div>
      </div>
      <Reading
        coin={coin}
        change={changeOf(coin.symbol)}
        quote={quote}
        failed={quote === undefined && current.isError}
        unavailable={quote === undefined && update?.availability === 'UNAVAILABLE'}
        layout={layout}
      />
      {/* Sized to its buttons: centred with left 50%, it would otherwise get only half the width. */}
      <fieldset
        aria-label="选择币种"
        className="absolute bottom-6 left-1/2 flex w-max max-w-[calc(100vw-2rem)] -translate-x-1/2 gap-1 overflow-x-auto rounded-overlay bg-ink-1/90 p-1 shadow-panel backdrop-blur-sm"
        onPointerEnter={() => {
          setRailHovered(true)
        }}
        onPointerLeave={() => {
          setRailHovered(false)
        }}
      >
        {COINS.map((each, index) => (
          <CoinButton
            key={each.symbol}
            platform={platform}
            coin={each}
            change={changeOf(each.symbol)}
            selected={index === selected}
            onPick={() => {
              setSelected(index)
              setPicked(true)
            }}
          />
        ))}
      </fieldset>
    </section>
  )
}
