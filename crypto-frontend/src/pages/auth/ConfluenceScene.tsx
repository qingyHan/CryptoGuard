import { useEffect, useRef, useState } from 'react'

import { Tag } from '@/shared/ui'

/**
 * The sign-in scene: an illustration of how the product reads a price. Six exchanges stream ticks
 * along curves into one fused reading at the centre; every few seconds one source drifts out of
 * tolerance, its ticks stop at the calibration circle and it is marked isolated, then it recovers.
 * The pointer stirs the streams; hovering an exchange names its role; dragging turns the ring.
 * Nothing here is market data, and the caption says so.
 */

const SOURCES = ['Binance', 'OKX', 'Bybit', 'Coinbase', 'Kraken', 'Bitget'] as const
/** Index of the source that drifts out of tolerance in the illustration. */
const DRIFTER = 4
const TICKS_PER_SOURCE = 70
/** Seconds the drifter spends inside, then outside, tolerance. */
const CYCLE = { inside: 6, outside: 4 }

interface Tick {
  source: number
  /** Progress along the stream, 0 at the exchange, 1 at the centre. */
  at: number
  speed: number
  /** Sideways offset from the stream's centre line, narrowing towards the centre. */
  lane: number
  pushX: number
  pushY: number
}

interface Point {
  x: number
  y: number
}

interface Palette {
  stream: string
  isolated: string
  core: string
  node: string
  label: string
  faint: string
  page: string
  /** The canvas font for exchange names: the caption size and the interface face, from the tokens. */
  font: string
}

function readPalette(): Palette {
  const style = getComputedStyle(document.documentElement)
  const token = (name: string): string => style.getPropertyValue(`--cg-${name}`).trim()
  const theme = (name: string): string => style.getPropertyValue(`--${name}`).trim()
  return {
    stream: token('consensus'),
    isolated: token('quarantine-fg'),
    core: token('brand'),
    node: token('text-2'),
    label: token('text-1'),
    faint: token('rule'),
    page: token('ink-0'),
    font: `600 ${theme('text-xs')} ${theme('font-sans')}`,
  }
}

function seeded(seed: number): () => number {
  let state = seed
  return () => {
    state = (state * 1_664_525 + 1_013_904_223) % 4_294_967_296
    return state / 4_294_967_296
  }
}

function makeTicks(): Tick[] {
  const random = seeded(17)
  return SOURCES.flatMap((_, source) =>
    Array.from({ length: TICKS_PER_SOURCE }, () => ({
      source,
      at: random(),
      speed: 0.0022 + random() * 0.0034,
      lane: (random() - 0.5) * 28,
      pushX: 0,
      pushY: 0,
    })),
  )
}

const quadratic = (from: Point, via: Point, to: Point, t: number): Point => ({
  x: (1 - t) * (1 - t) * from.x + 2 * (1 - t) * t * via.x + t * t * to.x,
  y: (1 - t) * (1 - t) * from.y + 2 * (1 - t) * t * via.y + t * t * to.y,
})

interface Layout {
  centre: Point
  core: number
  nodes: Point[]
  bends: Point[]
}

/** Below this width the ring sits higher and flatter, leaving the caption at the bottom clear. */
const NARROW = 640

/** Where the fused reading sits and how large it is; it depends on the size of the scene only. */
function coreOf(width: number, height: number): { centre: Point; core: number } {
  return {
    centre: { x: width / 2, y: height * (width < NARROW ? 0.55 : 0.62) },
    core: Math.max(26, Math.min(width, height) * 0.05),
  }
}

/** The radius of the turning scale around the reading; the status sits just below it. */
const scaleOf = (core: number): number => core * 2.6

function layoutOf(width: number, height: number, turn: number, drifting: boolean): Layout {
  const { centre, core } = coreOf(width, height)
  const radiusX = Math.min(width * 0.4, 640)
  const radiusY = Math.min(height * (width < NARROW ? 0.2 : 0.25), 230)
  const nodes = SOURCES.map((_, index) => {
    const angle = turn + (index / SOURCES.length) * Math.PI * 2 - Math.PI / 2
    const push = index === DRIFTER && drifting ? 1.16 : 1
    return { x: centre.x + Math.cos(angle) * radiusX * push, y: centre.y + Math.sin(angle) * radiusY * push }
  })
  const bends = nodes.map((node, index) => {
    const mid = { x: (node.x + centre.x) / 2, y: (node.y + centre.y) / 2 }
    const normal = { x: node.y - centre.y, y: centre.x - node.x }
    const length = Math.max(Math.hypot(normal.x, normal.y), 1)
    const bend = (index % 2 === 0 ? -1 : 1) * 64
    return { x: mid.x + (normal.x / length) * bend, y: mid.y + (normal.y / length) * bend }
  })
  return { centre, core, nodes, bends }
}

interface Frame {
  width: number
  height: number
  time: number
  turn: number
  drifting: boolean
  hovered: number
  pointer: Point | undefined
  moving: boolean
}

function draw(context: CanvasRenderingContext2D, ticks: Tick[], palette: Palette, frame: Frame): Point[] {
  const { width, height, time, drifting, hovered, pointer, moving } = frame
  const { centre, core, nodes, bends } = layoutOf(width, height, frame.turn, drifting)
  context.clearRect(0, 0, width, height)

  // Calibration circles and a slowly turning scale around the reading.
  context.lineWidth = 1
  for (let ring = 0; ring < 3; ring += 1) {
    context.globalAlpha = 0.7 - ring * 0.2
    context.strokeStyle = palette.faint
    context.setLineDash(ring === 1 ? [3, 6] : [])
    context.beginPath()
    context.arc(centre.x, centre.y, core * (1.7 + ring * 0.95), 0, Math.PI * 2)
    context.stroke()
  }
  context.setLineDash([])
  const scale = scaleOf(core)
  for (let mark = 0; mark < 72; mark += 1) {
    const angle = (mark / 72) * Math.PI * 2 + time * 0.1
    const outer = scale + (mark % 6 === 0 ? 10 : 5)
    context.globalAlpha = mark % 6 === 0 ? 0.6 : 0.25
    context.strokeStyle = palette.stream
    context.beginPath()
    context.moveTo(centre.x + Math.cos(angle) * scale, centre.y + Math.sin(angle) * scale)
    context.lineTo(centre.x + Math.cos(angle) * outer, centre.y + Math.sin(angle) * outer)
    context.stroke()
  }

  // Stream centre lines.
  nodes.forEach((node, index) => {
    const isolated = index === DRIFTER && drifting
    context.globalAlpha = index === hovered ? 0.55 : isolated ? 0.4 : 0.14
    context.strokeStyle = isolated ? palette.isolated : index === hovered ? palette.core : palette.stream
    context.lineWidth = index === hovered ? 2 : 1
    context.setLineDash(isolated ? [4, 6] : [])
    context.beginPath()
    context.moveTo(node.x, node.y)
    const bend = bends[index] ?? centre
    context.quadraticCurveTo(bend.x, bend.y, centre.x, centre.y)
    context.stroke()
  })
  context.setLineDash([])

  // Ticks: comets along each stream; the isolated source's ticks stop at the calibration circle.
  context.lineCap = 'round'
  for (const tick of ticks) {
    const isolated = tick.source === DRIFTER && drifting
    if (moving) tick.at += tick.speed * (tick.source === hovered ? 1.8 : 1)
    if (tick.at > 1) tick.at -= 1
    const node = nodes[tick.source] ?? centre
    const bend = bends[tick.source] ?? centre
    const here = quadratic(node, bend, centre, tick.at)
    const ahead = quadratic(node, bend, centre, Math.min(1, tick.at + 0.01))
    const dx = ahead.x - here.x
    const dy = ahead.y - here.y
    const step = Math.max(Math.hypot(dx, dy), 1e-6)
    let x = here.x + (-dy / step) * tick.lane * (1 - tick.at)
    let y = here.y + (dx / step) * tick.lane * (1 - tick.at)
    const toCentre = Math.hypot(x - centre.x, y - centre.y)
    if (isolated && toCentre < scale) {
      tick.at = 0
      continue
    }
    if (pointer !== undefined) {
      const px = x - pointer.x
      const py = y - pointer.y
      const distance = Math.hypot(px, py)
      if (distance < 120 && distance > 0) {
        const force = ((120 - distance) / 120) * 6
        tick.pushX += (px / distance) * force
        tick.pushY += (py / distance) * force
      }
    }
    tick.pushX *= 0.9
    tick.pushY *= 0.9
    x += tick.pushX
    y += tick.pushY
    const fade =
      Math.min(1, tick.at * 6) * Math.min(1, (1 - tick.at) * 8) * Math.min(1, Math.max(0.15, toCentre / (core * 2)))
    const tail = 8 + tick.speed * 1500
    context.globalAlpha = fade * 0.9
    context.strokeStyle = isolated ? palette.isolated : tick.source === hovered ? palette.core : palette.stream
    context.lineWidth = isolated ? 2.4 : 1.9
    context.beginPath()
    context.moveTo(x - (dx / step) * tail, y - (dy / step) * tail)
    context.lineTo(x, y)
    context.stroke()
  }

  // The fused reading: a breathing glow and the diamond used across the product.
  const glow = context.createRadialGradient(centre.x, centre.y, 0, centre.x, centre.y, core * 2.2)
  glow.addColorStop(0, palette.core)
  glow.addColorStop(1, 'transparent')
  context.globalAlpha = 0.28 + Math.sin(time * 2) * 0.06
  context.fillStyle = glow
  context.beginPath()
  context.arc(centre.x, centre.y, core * 2.2, 0, Math.PI * 2)
  context.fill()
  context.globalAlpha = 1
  context.fillStyle = palette.core
  context.beginPath()
  context.moveTo(centre.x, centre.y - core * 0.42)
  context.lineTo(centre.x + core * 0.42, centre.y)
  context.lineTo(centre.x, centre.y + core * 0.42)
  context.lineTo(centre.x - core * 0.42, centre.y)
  context.closePath()
  context.fill()

  // Exchanges.
  context.font = palette.font
  context.textAlign = 'center'
  nodes.forEach((node, index) => {
    const isolated = index === DRIFTER && drifting
    const colour = isolated ? palette.isolated : palette.node
    const radius = index === hovered ? 14 : 11
    context.globalAlpha = 0.16
    context.fillStyle = isolated ? palette.isolated : palette.core
    context.beginPath()
    context.arc(node.x, node.y, radius + 7, 0, Math.PI * 2)
    context.fill()
    context.globalAlpha = 1
    context.fillStyle = palette.page
    context.beginPath()
    context.arc(node.x, node.y, radius, 0, Math.PI * 2)
    context.fill()
    context.lineWidth = 2
    context.strokeStyle = colour
    context.setLineDash(isolated ? [3, 3] : [])
    context.stroke()
    context.setLineDash([])
    context.fillStyle = colour
    context.beginPath()
    context.arc(node.x, node.y, 3.5, 0, Math.PI * 2)
    context.fill()
    context.fillStyle = isolated ? palette.isolated : palette.label
    context.fillText(SOURCES[index] ?? '', node.x, node.y + radius + 20)
  })
  return nodes
}

/** Whether a source is isolated at `seconds` into the illustration. */
const driftingAt = (seconds: number): boolean => seconds % (CYCLE.inside + CYCLE.outside) >= CYCLE.inside

interface SceneEvents {
  /** The isolated state changed. */
  onDrift: (drifting: boolean) => void
  /** The pointer is over an exchange (its index and position), or over none. */
  onHover: (tip: { index: number; at: Point } | undefined) => void
  /** The scene was resized: where the status belongs, just below the turning scale. */
  onResize: (anchor: Point) => void
}

interface Scene {
  /** False under reduced motion: the scene then draws a still frame, and again only when the pointer moves. */
  animated: boolean
  /** Draws the frame for `now`, a requestAnimationFrame timestamp. */
  frame: (now: number) => void
  dispose: () => void
}

/** Sets up the scene on a canvas: its size, its pointer handling and its state, which outlives pauses. */
function createScene(canvas: HTMLCanvasElement, context: CanvasRenderingContext2D, events: SceneEvents): Scene {
  const animated = !matchMedia('(prefers-reduced-motion: reduce)').matches
  const ticks = makeTicks()
  let palette = readPalette()
  let width = 0
  let height = 0
  let turn = 0
  let drag: { x: number; turn: number } | undefined
  let pointer: Point | undefined
  let hovered = -1
  let nodes: Point[] = []
  let frames = 0
  let drifting = false
  const started = performance.now()

  const frame = (now: number): void => {
    const seconds = (now - started) / 1000
    frames += 1
    // Picks up a theme switch within a second.
    if (frames % 60 === 0) palette = readPalette()
    if (drag === undefined && animated) turn += 0.0008
    const isolated = animated && driftingAt(seconds)
    if (isolated !== drifting) {
      drifting = isolated
      events.onDrift(isolated)
    }
    nodes = draw(context, ticks, palette, {
      width,
      height,
      time: seconds,
      turn,
      drifting: isolated,
      hovered,
      pointer,
      moving: animated,
    })
  }
  /** Under reduced motion nothing runs a loop, so each change draws its own frame. */
  const still = (): void => {
    if (!animated) frame(performance.now())
  }

  const resize = (): void => {
    const box = canvas.getBoundingClientRect()
    const ratio = Math.min(2, Math.max(window.devicePixelRatio, 1))
    width = box.width
    height = box.height
    canvas.width = Math.round(width * ratio)
    canvas.height = Math.round(height * ratio)
    context.setTransform(ratio, 0, 0, ratio, 0, 0)
    const { centre, core } = coreOf(width, height)
    events.onResize({ x: centre.x, y: centre.y + scaleOf(core) + 18 })
    still()
  }
  resize()
  const observer = new ResizeObserver(resize)
  observer.observe(canvas)

  const locate = (event: PointerEvent): Point => {
    const box = canvas.getBoundingClientRect()
    return { x: event.clientX - box.left, y: event.clientY - box.top }
  }
  const move = (event: PointerEvent): void => {
    pointer = locate(event)
    if (drag !== undefined) {
      turn = drag.turn + (pointer.x - drag.x) / 260
      still()
      return
    }
    const here = pointer
    hovered = nodes.findIndex((node) => Math.hypot(node.x - here.x, node.y - here.y) < 26)
    canvas.style.cursor = hovered >= 0 ? 'pointer' : 'grab'
    const node = nodes[hovered]
    events.onHover(node === undefined ? undefined : { index: hovered, at: node })
    still()
  }
  const leave = (): void => {
    pointer = undefined
    hovered = -1
    events.onHover(undefined)
  }
  const press = (event: PointerEvent): void => {
    drag = { x: locate(event).x, turn }
    canvas.setPointerCapture(event.pointerId)
    canvas.style.cursor = 'grabbing'
  }
  const release = (): void => {
    drag = undefined
    canvas.style.cursor = 'grab'
  }
  canvas.addEventListener('pointermove', move)
  canvas.addEventListener('pointerleave', leave)
  canvas.addEventListener('pointerdown', press)
  canvas.addEventListener('pointerup', release)

  return {
    animated,
    frame,
    dispose() {
      observer.disconnect()
      canvas.removeEventListener('pointermove', move)
      canvas.removeEventListener('pointerleave', leave)
      canvas.removeEventListener('pointerdown', press)
      canvas.removeEventListener('pointerup', release)
    },
  }
}

export interface ConfluenceSceneProps {
  /** Holds the animation still, e.g. while a form is open over it; the last frame stays on screen. */
  paused: boolean
}

export function ConfluenceScene({ paused }: ConfluenceSceneProps): React.JSX.Element {
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const [scene, setScene] = useState<Scene | undefined>(undefined)
  const [drifting, setDrifting] = useState(false)
  const [tip, setTip] = useState<{ index: number; at: Point } | undefined>(undefined)
  const [anchor, setAnchor] = useState<Point | undefined>(undefined)

  useEffect(() => {
    const canvas = canvasRef.current
    const context = canvas?.getContext('2d') ?? null
    if (canvas === null || context === null) return undefined
    const created = createScene(canvas, context, { onDrift: setDrifting, onHover: setTip, onResize: setAnchor })
    setScene(created)
    return () => {
      created.dispose()
      setScene(undefined)
    }
  }, [])

  // Drawing hundreds of moving ticks every frame is the costliest thing on this page; nobody watches it
  // while filling in a form. Pausing keeps the scene, so it carries on where it stopped.
  useEffect(() => {
    if (scene === undefined || !scene.animated || paused) return undefined
    let frameId = 0
    const loop = (now: number): void => {
      scene.frame(now)
      frameId = requestAnimationFrame(loop)
    }
    frameId = requestAnimationFrame(loop)
    return () => {
      cancelAnimationFrame(frameId)
    }
  }, [scene, paused])

  const tipSource = tip === undefined ? undefined : SOURCES[tip.index]
  const tipIsolated = tip?.index === DRIFTER && drifting

  return (
    <div aria-hidden="true" className="absolute inset-0">
      <canvas ref={canvasRef} className="absolute inset-0 size-full cursor-grab touch-none" />
      {anchor !== undefined && (
        <div className="pointer-events-none absolute -translate-x-1/2" style={{ left: anchor.x, top: anchor.y }}>
          {drifting ? (
            <Tag tone="quarantine">{SOURCES[DRIFTER]} 已隔离 · 5 / 6 源参与融合</Tag>
          ) : (
            <Tag tone="ok">6 / 6 源共识</Tag>
          )}
        </div>
      )}
      {tip !== undefined && tipSource !== undefined && (
        <div
          className="pointer-events-none absolute z-10 w-52 -translate-x-1/2 -translate-y-[calc(100%+22px)] rounded-overlay bg-ink-1 p-3 text-sm shadow-overlay"
          style={{ left: tip.at.x, top: tip.at.y }}
        >
          <p className="font-semibold text-text-1">{tipSource}</p>
          <p className="mt-1 text-text-2">
            {tipIsolated
              ? '偏离超出容差，报价停在校准圈外，不参与融合。'
              : '独立采集的报价源，偏离在容差内，参与融合。'}
          </p>
        </div>
      )}
    </div>
  )
}
