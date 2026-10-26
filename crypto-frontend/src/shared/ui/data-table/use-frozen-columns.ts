import { useLayoutEffect, useState } from 'react'

interface Frozen {
  /** The columns they were measured for. */
  signature: string
  /** The width of the table's place when they were measured. */
  placeWidth: number
  widths: readonly number[]
}

/**
 * Column widths for a long table, measured once from the first rows drawn and then held. A table that
 * sizes its columns from their content works them out again from every cell whenever rows change,
 * which on a fast scroll is every frame; held widths spare that work and keep the columns from shifting
 * as other rows come into view. Measured again when the columns or the width of the table's place
 * change. Give the first ref to the header row and the second to the element the table sits in.
 */
export function useFrozenColumns(
  active: boolean,
  signature: string,
): [(row: HTMLTableRowElement | null) => void, (place: HTMLElement | null) => void, readonly number[] | undefined] {
  const [header, setHeader] = useState<HTMLTableRowElement | null>(null)
  const [place, setPlace] = useState<HTMLElement | null>(null)
  const [frozen, setFrozen] = useState<Frozen | undefined>(undefined)
  const widths = active && frozen?.signature === signature ? frozen.widths : undefined

  // The observer reports both elements once when it starts and again whenever either changes size.
  // Nothing held for these columns: measure the header cells, laid out by their content. Held, but the
  // place has changed width: let go, so the next report measures the columns laid out afresh.
  useLayoutEffect(() => {
    if (!active || header === null || place === null) return undefined
    const observer = new ResizeObserver(() => {
      const placeWidth = place.clientWidth
      const measured = [...header.cells].map((cell) => cell.getBoundingClientRect().width)
      setFrozen((current) => {
        if (current?.signature !== signature) return { signature, placeWidth, widths: measured }
        return current.placeWidth === placeWidth ? current : undefined
      })
    })
    observer.observe(place)
    observer.observe(header)
    return () => {
      observer.disconnect()
    }
  }, [active, header, place, signature])

  return [setHeader, setPlace, widths]
}
