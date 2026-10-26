import { useRef, type FocusEvent, type KeyboardEvent, type PointerEvent } from 'react'

export interface ResizeHandleProps {
  /** What it resizes, read out with its value: 「调整侧栏宽度」. */
  label: string
  /** The current width, in pixels. */
  value: number
  min: number
  max: number
  /** Keyboard step, in pixels. */
  step?: number
  /** The side the pane grows towards as the pointer moves: a left sidebar grows right, a right dock left. */
  grows: 'left' | 'right'
  /**
   * A new width. While dragging it is where the pointer is, not held to `min`/`max`, so the owner can
   * act on a drag past the edge (fold a sidebar, say); from the keyboard it is always in range.
   */
  onChange: (width: number) => void
  /** The pointer took hold of the edge. */
  onDragStart?: (() => void) | undefined
  /** The pointer let go, at this width (unclamped, as during the drag). */
  onRelease?: ((width: number) => void) | undefined
  onFocus?: (() => void) | undefined
  onBlur?: ((event: FocusEvent<HTMLInputElement>) => void) | undefined
  /** Placement on the pane's edge. */
  className?: string | undefined
}

/**
 * The edge of a resizable pane. It is a native range input: assistive technology reads it as a slider
 * with its width in pixels and can step it, and the keyboard works on it (arrows by `step`, Page keys
 * by four steps, Home and End to the limits; the arrow pointing the way the pane grows widens it).
 * The pointer drags the edge itself rather than the slider's track.
 */
export function ResizeHandle({
  label,
  value,
  min,
  max,
  step = 8,
  grows,
  onChange,
  onDragStart,
  onRelease,
  onFocus,
  onBlur,
  className = '',
}: ResizeHandleProps): React.JSX.Element {
  // Where a drag started: a gesture in progress, not a value to render.
  const drag = useRef<{ x: number; width: number; last: number } | undefined>(undefined)
  const sign = grows === 'right' ? 1 : -1
  const clamp = (width: number): number => Math.min(max, Math.max(min, width))

  const onKeyDown = (event: KeyboardEvent<HTMLInputElement>): void => {
    const by: Readonly<Record<string, number>> = {
      ArrowRight: sign * step,
      ArrowLeft: -sign * step,
      ArrowUp: step,
      ArrowDown: -step,
      PageUp: 4 * step,
      PageDown: -4 * step,
      Home: min - value,
      End: max - value,
    }
    const change = by[event.key]
    if (change === undefined) return
    event.preventDefault()
    onChange(clamp(value + change))
  }
  const onPointerDown = (event: PointerEvent<HTMLInputElement>): void => {
    if (event.button !== 0) return
    // The edge is dragged, not the slider's thumb along its own track.
    event.preventDefault()
    event.currentTarget.setPointerCapture(event.pointerId)
    drag.current = { x: event.clientX, width: value, last: value }
    onDragStart?.()
  }
  const onPointerMove = (event: PointerEvent<HTMLInputElement>): void => {
    const start = drag.current
    if (start === undefined) return
    const width = Math.round(start.width + sign * (event.clientX - start.x))
    start.last = width
    onChange(width)
  }
  const end = (): void => {
    const start = drag.current
    drag.current = undefined
    if (start !== undefined) onRelease?.(start.last)
  }

  return (
    <input
      type="range"
      aria-label={label}
      aria-valuetext={`${String(value)} 像素`}
      title={label}
      min={min}
      max={max}
      step={step}
      value={clamp(value)}
      onChange={(event) => {
        onChange(clamp(Number(event.target.value)))
      }}
      onKeyDown={onKeyDown}
      onFocus={onFocus}
      onBlur={onBlur}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={end}
      onPointerCancel={end}
      className={`m-0 h-full w-2 cursor-col-resize touch-none appearance-none bg-transparent transition-colors duration-150 ease-out outline-none hover:bg-brand/30 focus-visible:bg-brand [&::-moz-range-thumb]:size-0 [&::-moz-range-thumb]:border-0 [&::-webkit-slider-thumb]:size-0 [&::-webkit-slider-thumb]:appearance-none ${className}`}
    />
  )
}
