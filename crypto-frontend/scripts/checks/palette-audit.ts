/**
 * Audits design/palette.json: every colour used as text must be readable on the surfaces it
 * sits on, controls must be distinguishable from their surface, and colours that encode
 * different meanings must stay apart under normal and simulated colour-deficient vision.
 */
import { blend, contrastRatio, perceivedDistance, VISIONS } from './colour-science.ts'
import type { Palette, ThemePalette } from './palette.ts'

export interface AuditLine {
  theme: string
  check: string
  value: number
  limit: number
  passed: boolean
  note?: string
}

type Theme = keyof Palette['themes']

function colourOf(theme: ThemePalette, key: string): string {
  const fromMark = Object.entries(theme.mark).find(([name]) => name === key)
  const fromText = Object.entries(theme.text).find(([name]) => name === key)
  const found = fromMark ?? fromText
  if (found === undefined) throw new Error(`palette has no mark or text colour "${key}"`)
  return found[1]
}

export function auditPalette(palette: Palette): AuditLine[] {
  const { rules } = palette
  const lines: AuditLine[] = []
  for (const [theme, key] of rules.graphicContrastAccepted) colourOf(palette.themes[theme], key)
  for (const name of ['dark', 'light'] as const satisfies readonly Theme[]) {
    const theme = palette.themes[name]
    const { ink0, ink1, ink2 } = theme.surface
    const push = (check: string, value: number, limit: number): void => {
      lines.push({ theme: name, check, value, limit, passed: value >= limit })
    }
    const surfaces = [ink0, ink1, ink2]
    const worstOn = (colour: string): number => Math.min(...surfaces.map((surface) => contrastRatio(colour, surface)))

    for (const [key, colour] of Object.entries(theme.text)) {
      push(`text ${key}`, worstOn(colour), rules.minTextContrast)
    }
    for (const [key, colour] of Object.entries(theme.fg)) {
      push(`fg ${key}`, worstOn(colour), rules.minTextContrast)
    }
    // A badge is its foreground on its own mark colour tinted over whichever surface it sits on
    // (page, panel or hovered row), so the worst of the three tints is what counts.
    for (const [key, colour] of Object.entries(theme.fg)) {
      const tints = surfaces.map((surface) => blend(colourOf(theme, key), surface, theme.badgeAlpha))
      push(`badge ${key}`, Math.min(...tints.map((tint) => contrastRatio(colour, tint))), rules.minTextContrast)
    }
    // Marks (dots, ticks, fills) are graphical objects: WCAG 1.4.11 asks for 3:1 against their
    // surface. A mark may fall short only if it is listed with the redundant encoding that carries
    // its meaning instead (04 §2.3).
    for (const [key, colour] of Object.entries(theme.mark)) {
      const worst = worstOn(colour)
      const accepted = rules.graphicContrastAccepted.find(([t, k]) => t === name && k === key)
      if (accepted === undefined) {
        push(`mark ${key}`, worst, rules.minGraphicContrast)
      } else if (worst >= rules.minGraphicContrast) {
        // The exception is no longer needed; keeping it would let the colour regress unnoticed.
        lines.push({ theme: name, check: `stale exception mark ${key}`, value: worst, limit: 0, passed: false })
      } else {
        lines.push({
          theme: name,
          check: `accepted mark ${key}`,
          value: worst,
          limit: 0,
          passed: true,
          note: accepted[2],
        })
      }
    }
    push('on-brand on brand', contrastRatio(theme.control.onBrand, theme.text.brand), rules.minTextContrast)
    // Inputs also sit on ink-2 (dialogs, popovers, the command palette), so all three surfaces count.
    push('control border', worstOn(theme.control.ruleStrong), rules.minControlContrast)
    // A primary button is a filled control: its label must read on the fill, and the fill must stand
    // out from every surface the button can sit on.
    push('on-accent on accent', contrastRatio(theme.control.onAccent, theme.control.accent), rules.minTextContrast)
    push('accent fill', worstOn(theme.control.accent), rules.minControlContrast)
    // A solid badge is its label on the mark itself, whatever surface it sits on.
    for (const [key, colour] of Object.entries(theme.onMark)) {
      push(`solid badge ${key}`, contrastRatio(colour, colourOf(theme, key)), rules.minTextContrast)
    }

    for (const [setName, set] of Object.entries(rules.separableSets)) {
      for (const [index, a] of set.keys.entries()) {
        for (const b of set.keys.slice(index + 1)) {
          const ca = colourOf(theme, a)
          const cb = colourOf(theme, b)
          const worst = Math.min(...VISIONS.map((vision) => perceivedDistance(ca, cb, vision)))
          push(`ΔE ${setName} ${a}–${b}`, worst, set.minDelta)
        }
      }
    }
    for (const [a, b, note] of rules.acceptedWithRedundantEncoding) {
      const worst = Math.min(
        ...VISIONS.map((vision) => perceivedDistance(colourOf(theme, a), colourOf(theme, b), vision)),
      )
      lines.push({ theme: name, check: `accepted ${a}–${b}`, value: worst, limit: 0, passed: true, note })
    }
  }
  return lines
}
