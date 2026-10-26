/**
 * The drawing behind the sign-in page's market scene: a dot grid lit around the instrument, the
 * selected coin's real one-minute candles as a faint landscape, one stream per exchange flowing into
 * the instrument, and the calibration ring with each exchange's deviation marked on it. The DOM draws
 * everything that carries text; this module and the component share one layout (`sceneLayout`).
 */
import type { Candle } from '@/domains/market'

interface Point {
  x: number
  y: number
}

/** How an exchange stands behind the fused price; `isolated` has no price and does not reach it. */
type StreamState = 'adopted' | 'down-weighted' | 'isolated'

export interface StreamSource {
  name: string
  state: StreamState
  /** Offset from the fused price in basis points; undefined when the exchange has no price. */
  offsetBps: number | undefined
}

export interface SceneLayout {
  width: number
  height: number
  narrow: boolean
  /** The instrument's centre and the radius of its calibration ring. */
  core: Point
  ring: number
  /** Where each exchange card sits (its centre) and where its stream leaves it, in source order. */
  cards: { centre: Point; exit: Point }[]
  /** Card size, so the DOM and the streams agree. */
  card: { width: number; height: number }
  /** Where the reading sits: left-aligned beside the ring when wide, centred below it when narrow. */
  reading: Point
  /** The band the candles are drawn in. */
  chart: { top: number; bottom: number }
}

/** The candles span the last two hours, one minute apart, whether or not the backend has them all. */
export const CANDLE_WINDOW = 120
const MINUTE = 60_000

/** Below this width the exchanges sit in a row above the instrument. */
const NARROW = 960

export function sceneLayout(width: number, height: number, sources: number): SceneLayout {
  const narrow = width < NARROW
  if (narrow) {
    const ring = 56
    const gap = 8
    const cardWidth = Math.min(168, (width - 32 - gap * Math.max(sources - 1, 0)) / Math.max(sources, 1))
    const card = { width: cardWidth, height: 60 }
    const rowY = 92 + card.height / 2
    const core = { x: width / 2, y: Math.max(rowY + 150, height * 0.42) }
    const span = sources * card.width + Math.max(sources - 1, 0) * gap
    const cards = Array.from({ length: sources }, (_, index) => {
      const x = (width - span) / 2 + index * (card.width + gap) + card.width / 2
      return { centre: { x, y: rowY }, exit: { x, y: rowY + card.height / 2 } }
    })
    return {
      width,
      height,
      narrow,
      core,
      ring,
      cards,
      card,
      reading: { x: width / 2, y: core.y + ring + 28 },
      chart: { top: height * 0.5, bottom: height * 0.86 },
    }
  }
  const ring = 84
  const card = { width: 216, height: 76 }
  const core = { x: width * 0.56, y: height * 0.5 }
  const spacing = Math.min(118, (height * 0.56) / Math.max(sources, 1))
  const left = Math.max(32, width * 0.1)
  const cards = Array.from({ length: sources }, (_, index) => {
    const y = core.y + (index - (sources - 1) / 2) * spacing
    return { centre: { x: left + card.width / 2, y }, exit: { x: left + card.width, y } }
  })
  return {
    width,
    height,
    narrow,
    core,
    ring,
    cards,
    card,
    reading: { x: core.x + ring + 44, y: core.y },
    chart: { top: height * 0.2, bottom: height * 0.9 },
  }
}

interface Palette {
  page: string
  dot: string
  rule: string
  brand: string
  up: string
  down: string
  adopted: string
  downWeighted: string
  isolated: string
}

function readPalette(): Palette {
  const style = getComputedStyle(document.documentElement)
  const token = (name: string): string => style.getPropertyValue(`--cg-${name}`).trim()
  return {
    page: token('ink-0'),
    dot: token('text-3'),
    rule: token('rule-strong'),
    brand: token('brand'),
    up: token('up'),
    down: token('down'),
    adopted: token('consensus'),
    downWeighted: token('warning'),
    isolated: token('critical'),
  }
}

/** Where a stream runs: from the card's exit to the edge of the ring, as a cubic curve. */
function streamCurve(layout: SceneLayout, index: number): [Point, Point, Point, Point] {
  const exit = layout.cards[index]?.exit ?? layout.core
  const { core, ring, narrow } = layout
  if (narrow) {
    const end = { x: core.x + (exit.x - core.x) * 0.25, y: core.y - ring }
    return [exit, { x: exit.x, y: exit.y + 60 }, { x: end.x, y: end.y - 70 }, end]
  }
  const angle = Math.atan2(exit.y - core.y, exit.x - core.x)
  const end = { x: core.x + Math.cos(angle) * ring, y: core.y + Math.sin(angle) * ring }
  const reach = (end.x - exit.x) * 0.45
  return [exit, { x: exit.x + reach, y: exit.y }, { x: end.x - reach, y: end.y }, end]
}

function pointOn([a, b, c, d]: [Point, Point, Point, Point], t: number): Point {
  const u = 1 - t
  return {
    x: u * u * u * a.x + 3 * u * u * t * b.x + 3 * u * t * t * c.x + t * t * t * d.x,
    y: u * u * u * a.y + 3 * u * u * t * b.y + 3 * u * t * t * c.y + t * t * t * d.y,
  }
}

/** How far along its stream an isolated exchange's particles get before the gate stops them. */
const GATE = 0.58
const PARTICLES = 22

interface Particle {
  at: number
  speed: number
  /** How far the pointer has pushed the particle off its stream; it drifts back. */
  pushX: number
  pushY: number
}

/** One dot of the grid, and how bright it is at rest (brighter near the instrument). */
interface Dot {
  x: number
  y: number
  rest: number
}

/** A ripple that a new fused price sends out from the instrument, in the direction's colour. */
interface Ripple {
  start: number
  direction: 'up' | 'down'
}

/** How far the pointer lights and pushes the grid and the streams. */
const POINTER_REACH = 150
/** How long a price ripple takes to cross the screen. */
const RIPPLE_MS = 1_800

function seeded(seed: number): () => number {
  let state = seed
  return () => {
    state = (state * 1_664_525 + 1_013_904_223) % 4_294_967_296
    return state / 4_294_967_296
  }
}

const colourOf = (palette: Palette, state: StreamState): string =>
  state === 'adopted' ? palette.adopted : state === 'down-weighted' ? palette.downWeighted : palette.isolated

/** How far the ring's marks reach either side of the top, for an offset at the scale's end. */
const MARK_SWEEP = (70 / 180) * Math.PI
/** The deviation, in basis points, at the end of the ring's scale. */
const MARK_SCALE_BPS = 10

export interface MarketCanvas {
  /** False under reduced motion: frames are then drawn only when something changes. */
  readonly animated: boolean
  /** Follows the reader's motion setting as it changes; turning motion off draws a still frame at once. */
  setAnimated: (on: boolean) => void
  setLayout: (layout: SceneLayout) => void
  setSources: (sources: readonly StreamSource[]) => void
  /** The candles of the selected symbol; another symbol's series is revealed from the left. */
  setCandles: (symbol: string, candles: readonly Candle[]) => void
  /** The exchange whose card the pointer is on, if any. */
  setFocus: (name: string | undefined) => void
  /** Where the pointer is over the scene, if it is. */
  setPointer: (point: Point | undefined) => void
  /**
   * The selected coin's fused price. A change of price for the same coin sends a ripple across the
   * grid from the instrument, green when it rose and red when it fell.
   */
  setPrice: (symbol: string, price: number) => void
  /** Draws the frame for `now` (a requestAnimationFrame timestamp). */
  frame: (now: number) => void
}

export function createMarketCanvas(canvas: HTMLCanvasElement, context: CanvasRenderingContext2D): MarketCanvas {
  let animated = !matchMedia('(prefers-reduced-motion: reduce)').matches
  const random = seeded(29)
  let palette = readPalette()
  let layout: SceneLayout | undefined
  let sources: readonly StreamSource[] = []
  let particles: Particle[][] = []
  let candles: readonly Candle[] = []
  let candleSymbol = ''
  let revealFrom = 0
  let focus: string | undefined
  let frames = 0
  let last = 0
  let dots: Dot[] = []
  /** The pointer as the user moves it, and as drawn: the drawn one follows with a little lag. */
  let pointerTarget: Point | undefined
  let pointer: Point | undefined
  let ripples: Ripple[] = []
  let priced: { symbol: string; price: number } | undefined

  const resetParticles = (): void => {
    particles = sources.map(() =>
      Array.from({ length: PARTICLES }, () => ({
        at: random(),
        speed: 0.0026 + random() * 0.0024,
        pushX: 0,
        pushY: 0,
      })),
    )
  }

  /** Lays the grid out for the layout: a dot every 26 px, brighter near the instrument. */
  const layDots = (): void => {
    if (layout === undefined) return
    const { width, height, core } = layout
    const spread = Math.min(width, height) * 0.42
    const step = 26
    const next: Dot[] = []
    for (let y = step / 2; y < height; y += step) {
      for (let x = step / 2; x < width; x += step) {
        const distance = Math.hypot(x - core.x, y - core.y)
        next.push({ x, y, rest: 0.07 + 0.38 * Math.exp(-(distance * distance) / (2 * spread * spread)) })
      }
    }
    dots = next
  }

  /**
   * The grid as it is now: each dot at rest, lit and pushed aside near the pointer, and lit in the
   * direction's colour where a price ripple is passing.
   */
  const drawGrid = (now: number): void => {
    if (layout === undefined) return
    const { core } = layout
    ripples = ripples.filter((ripple) => now - ripple.start < RIPPLE_MS)
    const reach = Math.hypot(layout.width, layout.height)
    const fronts = ripples.map((ripple) => {
      const progress = (now - ripple.start) / RIPPLE_MS
      return { radius: progress * reach, strength: 1 - progress, direction: ripple.direction }
    })
    for (const dot of dots) {
      let { x, y } = dot
      let alpha = dot.rest
      let size = 2
      if (pointer !== undefined) {
        const dx = x - pointer.x
        const dy = y - pointer.y
        const distance = Math.hypot(dx, dy)
        if (distance < POINTER_REACH) {
          const near = 1 - distance / POINTER_REACH
          alpha += near * near * 0.6
          size += near * 1.6
          // Dots lean away from the pointer, as if it pressed into the grid.
          const lean = (near * 7) / Math.max(distance, 1)
          x += dx * lean
          y += dy * lean
        }
      }
      let tint: 'up' | 'down' | undefined
      for (const front of fronts) {
        const band = Math.abs(Math.hypot(dot.x - core.x, dot.y - core.y) - front.radius)
        if (band < 46) {
          const lit = (1 - band / 46) * front.strength
          alpha += lit * 0.7
          size += lit * 1.4
          tint = front.direction
        }
      }
      context.globalAlpha = Math.min(1, alpha)
      context.fillStyle = tint === undefined ? palette.dot : tint === 'up' ? palette.up : palette.down
      context.fillRect(x - size / 2, y - size / 2, size, size)
    }
  }

  /** A ring leaving the coin with each ripple, so the instrument itself shows the tick. */
  const drawPing = (now: number): void => {
    if (layout === undefined) return
    const { core, ring } = layout
    for (const ripple of ripples) {
      const progress = Math.min(1, (now - ripple.start) / 900)
      if (progress >= 1) continue
      context.globalAlpha = (1 - progress) * 0.8
      context.strokeStyle = ripple.direction === 'up' ? palette.up : palette.down
      context.lineWidth = 2
      context.beginPath()
      context.arc(core.x, core.y, ring * (1 + progress * 0.9), 0, Math.PI * 2)
      context.stroke()
    }
  }

  const drawCandles = (now: number): void => {
    const latest = candles.at(-1)
    if (layout === undefined || latest === undefined) return
    const { width, chart } = layout
    const lows = candles.map((candle) => candle.low)
    const highs = candles.map((candle) => candle.high)
    const low = Math.min(...lows)
    const high = Math.max(...highs)
    const span = Math.max(high - low, high * 1e-6)
    const y = (price: number): number => chart.bottom - ((price - low) / span) * (chart.bottom - chart.top)
    // A fixed time axis: the newest candle at the right edge, each earlier one a slot further left by
    // its open time, so a short history stays narrow and a missing minute stays a gap.
    const slot = width / CANDLE_WINDOW
    // The candles fade out around the instrument and its reading, so the price reads clean over them.
    const quiet = {
      x: layout.narrow ? layout.core.x : layout.core.x + layout.ring * 1.8,
      y: layout.narrow ? layout.reading.y : layout.core.y,
      rx: layout.narrow ? width * 0.62 : width * 0.3,
      ry: layout.ring * (layout.narrow ? 2.6 : 2.4),
    }
    const presence = (at: Point): number => {
      const d = ((at.x - quiet.x) / quiet.rx) ** 2 + ((at.y - quiet.y) / quiet.ry) ** 2
      return 0.15 + 0.85 * (1 - Math.exp(-d * 1.6))
    }
    // A new series sweeps in from the left over 900 ms; under reduced motion it is there at once.
    const reveal = animated ? Math.min(1, (now - revealFrom) / 900) : 1
    const shown = Math.ceil(candles.length * (1 - (1 - reveal) ** 3))
    for (let index = 0; index < shown; index += 1) {
      const candle = candles[index]
      if (candle === undefined) continue
      const x = width - slot / 2 - ((latest.openTime - candle.openTime) / MINUTE) * slot
      if (x < 0) continue
      const rising = candle.close >= candle.open
      const middle = y((candle.open + candle.close) / 2)
      context.globalAlpha = (index === candles.length - 1 ? 0.55 : 0.18) * presence({ x, y: middle })
      context.strokeStyle = rising ? palette.up : palette.down
      context.fillStyle = context.strokeStyle
      context.lineWidth = 1
      context.beginPath()
      context.moveTo(x, y(candle.high))
      context.lineTo(x, y(candle.low))
      context.stroke()
      const top = y(Math.max(candle.open, candle.close))
      const body = Math.max(1, y(Math.min(candle.open, candle.close)) - top)
      context.fillRect(x - slot * 0.32, top, slot * 0.64, body)
    }
  }

  /** How busy trading is now against the series: the last candle's trades over the median, 0.6–1.8. */
  const activity = (): number => {
    const counts = candles.flatMap((candle) => (candle.trades === undefined ? [] : [candle.trades]))
    const latest = counts.at(-1)
    if (latest === undefined || counts.length < 3) return 1
    const median = counts.toSorted((a, b) => a - b)[Math.floor(counts.length / 2)] ?? latest
    return Math.min(1.8, Math.max(0.6, median > 0 ? latest / median : 1))
  }

  const drawStreams = (step: number): void => {
    if (layout === undefined) return
    const pace = activity()
    context.lineCap = 'round'
    sources.forEach((source, index) => {
      const curve = streamCurve(layout ?? sceneLayout(0, 0, 0), index)
      const colour = colourOf(palette, source.state)
      const focused = focus === source.name
      const dimmed = focus !== undefined && !focused
      // The bed of the stream; an isolated exchange's bed stops at the gate.
      context.globalAlpha = dimmed ? 0.08 : 0.22
      context.strokeStyle = colour
      context.lineWidth = focused ? 2 : 1
      context.setLineDash(source.state === 'isolated' ? [3, 5] : [])
      context.beginPath()
      const end = source.state === 'isolated' ? GATE : 1
      for (let t = 0; t <= end + 1e-9; t += 0.02) {
        const point = pointOn(curve, Math.min(t, end))
        if (t === 0) context.moveTo(point.x, point.y)
        else context.lineTo(point.x, point.y)
      }
      context.stroke()
      context.setLineDash([])
      if (source.state === 'isolated') {
        // The gate: a short bar across the stream where the engine stops the exchange.
        const gate = pointOn(curve, GATE)
        const ahead = pointOn(curve, GATE + 0.01)
        const angle = Math.atan2(ahead.y - gate.y, ahead.x - gate.x) + Math.PI / 2
        context.globalAlpha = dimmed ? 0.3 : 0.9
        context.lineWidth = 2.5
        context.beginPath()
        context.moveTo(gate.x - Math.cos(angle) * 9, gate.y - Math.sin(angle) * 9)
        context.lineTo(gate.x + Math.cos(angle) * 9, gate.y + Math.sin(angle) * 9)
        context.stroke()
      }
      for (const particle of particles[index] ?? []) {
        particle.at += particle.speed * pace * step
        if (particle.at > end) particle.at -= end
        const onStream = pointOn(curve, particle.at)
        // The pointer parts the stream; particles drift back once it has passed.
        if (pointer !== undefined && step > 0) {
          const dx = onStream.x + particle.pushX - pointer.x
          const dy = onStream.y + particle.pushY - pointer.y
          const distance = Math.hypot(dx, dy)
          if (distance < POINTER_REACH * 0.8 && distance > 0) {
            const force = ((POINTER_REACH * 0.8 - distance) / (POINTER_REACH * 0.8)) * 2.4 * step
            particle.pushX += (dx / distance) * force
            particle.pushY += (dy / distance) * force
          }
        }
        particle.pushX *= 0.92
        particle.pushY *= 0.92
        const behind = pointOn(curve, Math.max(0, particle.at - 0.035))
        const head = { x: onStream.x + particle.pushX, y: onStream.y + particle.pushY }
        const tail = { x: behind.x + particle.pushX, y: behind.y + particle.pushY }
        const fade =
          Math.min(1, particle.at * 8) * (source.state === 'isolated' ? Math.min(1, (end - particle.at) * 6) : 1)
        context.globalAlpha = (dimmed ? 0.25 : focused ? 1 : 0.8) * fade
        context.lineWidth = focused ? 2.6 : 2
        context.beginPath()
        context.moveTo(tail.x, tail.y)
        context.lineTo(head.x, head.y)
        context.stroke()
      }
    })
  }

  const drawRing = (now: number): void => {
    if (layout === undefined) return
    const { core, ring } = layout
    context.lineWidth = 1
    context.strokeStyle = palette.rule
    for (const [radius, alpha] of [
      [ring, 0.9],
      [ring * 1.32, 0.45],
    ] as const) {
      context.globalAlpha = alpha
      context.beginPath()
      context.arc(core.x, core.y, radius, 0, Math.PI * 2)
      context.stroke()
    }
    // The scale between the circles turns slowly while the scene runs.
    const turn = animated ? now / 24_000 : 0
    for (let mark = 0; mark < 90; mark += 1) {
      const angle = (mark / 90) * Math.PI * 2 + turn
      const major = mark % 15 === 0
      const inner = ring * 1.06
      const outer = ring * (major ? 1.22 : 1.13)
      context.globalAlpha = major ? 0.7 : 0.3
      context.beginPath()
      context.moveTo(core.x + Math.cos(angle) * inner, core.y + Math.sin(angle) * inner)
      context.lineTo(core.x + Math.cos(angle) * outer, core.y + Math.sin(angle) * outer)
      context.stroke()
    }
    // The fused price is the zero at the top; each priced exchange sits at its deviation.
    const top = -Math.PI / 2
    const zeroAt = { x: core.x, y: core.y - ring * 1.32 }
    context.globalAlpha = 1
    context.fillStyle = palette.brand
    context.beginPath()
    context.moveTo(zeroAt.x, zeroAt.y + 6)
    context.lineTo(zeroAt.x - 5, zeroAt.y - 3)
    context.lineTo(zeroAt.x + 5, zeroAt.y - 3)
    context.closePath()
    context.fill()
    for (const source of sources) {
      if (source.offsetBps === undefined) continue
      const share = Math.max(-1, Math.min(1, source.offsetBps / MARK_SCALE_BPS))
      const angle = top + share * MARK_SWEEP
      const radius = ring * 1.32
      context.globalAlpha = focus === undefined || focus === source.name ? 1 : 0.35
      context.fillStyle = colourOf(palette, source.state)
      context.beginPath()
      context.arc(core.x + Math.cos(angle) * radius, core.y + Math.sin(angle) * radius, 4, 0, Math.PI * 2)
      context.fill()
    }
  }

  /** Light behind the coin: the brand colour fading into the page, drawn under everything else. */
  const drawHalo = (): void => {
    if (layout === undefined || palette.brand === '' || palette.page === '') return
    const { core, ring } = layout
    const halo = context.createRadialGradient(core.x, core.y, ring * 0.3, core.x, core.y, ring * 2.6)
    halo.addColorStop(0, palette.brand)
    halo.addColorStop(1, palette.page)
    context.globalAlpha = 0.18
    context.fillStyle = halo
    context.beginPath()
    context.arc(core.x, core.y, ring * 2.6, 0, Math.PI * 2)
    context.fill()
  }

  const frame = (now: number): void => {
    frames += 1
    // Picks up a theme switch within about a second.
    if (frames % 60 === 0) palette = readPalette()
    const step = last === 0 ? 1 : Math.min(3, (now - last) / 16.7)
    last = now
    if (pointerTarget === undefined) pointer = undefined
    else if (pointer === undefined || !animated) pointer = pointerTarget
    else {
      // The drawn pointer eases towards the real one, so the grid swells rather than jumps.
      const ease = Math.min(1, 0.22 * step)
      pointer = {
        x: pointer.x + (pointerTarget.x - pointer.x) * ease,
        y: pointer.y + (pointerTarget.y - pointer.y) * ease,
      }
    }
    if (layout === undefined) return
    context.clearRect(0, 0, layout.width, layout.height)
    drawHalo()
    drawGrid(now)
    drawCandles(now)
    drawStreams(animated ? step : 0)
    drawRing(now)
    drawPing(now)
    context.globalAlpha = 1
  }

  const still = (): void => {
    if (!animated) frame(performance.now())
  }
  // A pointer moves many times a frame: under reduced motion its still frames are drawn once per frame.
  let stillQueued = false
  const stillSoon = (): void => {
    if (animated || stillQueued) return
    stillQueued = true
    requestAnimationFrame((now) => {
      stillQueued = false
      if (!animated) frame(now)
    })
  }

  return {
    get animated() {
      return animated
    },
    setAnimated(on) {
      if (on === animated) return
      animated = on
      still()
    },
    setLayout(next) {
      layout = next
      const ratio = Math.min(2, Math.max(window.devicePixelRatio, 1))
      canvas.width = Math.round(next.width * ratio)
      canvas.height = Math.round(next.height * ratio)
      context.setTransform(ratio, 0, 0, ratio, 0, 0)
      layDots()
      still()
    },
    setSources(next) {
      const changed = next.map((source) => source.name).join() !== sources.map((source) => source.name).join()
      sources = next
      if (changed) resetParticles()
      still()
    },
    setCandles(symbol, next) {
      if (symbol !== candleSymbol) revealFrom = performance.now()
      candleSymbol = symbol
      candles = next
      still()
    },
    setFocus(name) {
      focus = name
      still()
    },
    setPointer(point) {
      pointerTarget = point
      stillSoon()
    },
    setPrice(symbol, price) {
      // Under reduced motion there is no ripple: a still frame cannot show one passing.
      if (animated && priced?.symbol === symbol && priced.price !== price) {
        ripples = [...ripples.slice(-2), { start: performance.now(), direction: price > priced.price ? 'up' : 'down' }]
      }
      priced = { symbol, price }
    },
    frame,
  }
}
