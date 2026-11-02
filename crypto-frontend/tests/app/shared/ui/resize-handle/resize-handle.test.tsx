import { fireEvent, render, screen } from '@testing-library/react'
import { useState } from 'react'
import { describe, expect, it, vi } from 'vitest'

import { ResizeHandle } from '@/shared/ui'

/** A handle with its own width, reporting every change and every release. */
function Harness({ onRelease }: { onRelease: (width: number) => void }): React.JSX.Element {
  const [width, setWidth] = useState(300)
  return (
    <>
      <ResizeHandle
        label="调整宽度"
        value={width}
        min={200}
        max={400}
        grows="left"
        onChange={setWidth}
        onRelease={onRelease}
      />
      <output aria-label="宽度">{width}</output>
    </>
  )
}

const width = (): string => screen.getByRole('status', { name: '宽度' }).textContent

describe('ResizeHandle', () => {
  it('follows the slider’s own value, as assistive technology sets it, held to the range', () => {
    render(<Harness onRelease={vi.fn<(width: number) => void>()} />)
    const handle = screen.getByRole('slider', { name: '调整宽度' })
    fireEvent.change(handle, { target: { value: '360' } })
    expect(width()).toBe('360')
    expect(handle).toHaveAttribute('aria-valuetext', '360 像素')
  })

  it('leaves keys it does not use to the page', () => {
    render(<Harness onRelease={vi.fn<(width: number) => void>()} />)
    const handle = screen.getByRole('slider', { name: '调整宽度' })
    // fireEvent returns false when the event's default was prevented.
    expect(fireEvent.keyDown(handle, { key: 'Tab' })).toBe(true)
    expect(fireEvent.keyDown(handle, { key: 'ArrowLeft' })).toBe(false)
    // Growing to the left: the left arrow widens it.
    expect(width()).toBe('308')
  })

  it('drags with the primary button only, and ignores moves and releases outside a drag', () => {
    HTMLElement.prototype.setPointerCapture = () => undefined
    const onRelease = vi.fn<(width: number) => void>()
    render(<Harness onRelease={onRelease} />)
    const handle = screen.getByRole('slider', { name: '调整宽度' })

    fireEvent.pointerDown(handle, { button: 2, clientX: 500, pointerId: 1 })
    fireEvent.pointerMove(handle, { clientX: 450, pointerId: 1 })
    fireEvent.pointerUp(handle, { clientX: 450, pointerId: 1 })
    expect(width()).toBe('300')
    expect(onRelease).not.toHaveBeenCalled()

    fireEvent.pointerDown(handle, { button: 0, clientX: 500, pointerId: 1 })
    fireEvent.pointerMove(handle, { clientX: 450, pointerId: 1 })
    fireEvent.pointerCancel(handle, { pointerId: 1 })
    // Pulled 50px to the left of a pane growing left: 50px wider.
    expect(width()).toBe('350')
    expect(onRelease).toHaveBeenCalledWith(350)
  })
})
