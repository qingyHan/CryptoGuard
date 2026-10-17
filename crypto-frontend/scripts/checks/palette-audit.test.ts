import { describe, expect, it } from 'vitest'

import { readJson } from '../lib/json.ts'
import { auditPalette } from './palette-audit.ts'
import { paletteSchema, type Palette } from './palette.ts'

const audited = readJson('design/palette.json', paletteSchema)

function variant(change: (palette: Palette) => void): Palette {
  const copy = structuredClone(audited)
  change(copy)
  return copy
}

const failures = (palette: Palette): string[] =>
  auditPalette(palette)
    .filter((line) => !line.passed)
    .map((line) => `${line.theme} ${line.check}`)

describe('palette audit', () => {
  it('passes the committed palette', () => {
    expect(failures(audited)).toEqual([])
  })

  it('fails text that is unreadable on the darkest or lightest surface it can sit on', () => {
    // Readable on the panel colour but not on the page background.
    const palette = variant((p) => {
      p.themes.dark.text.text3 = '#5a6577'
    })
    expect(failures(palette)).toEqual(['dark text text3'])
  })

  it('fails a badge whose tinted background drags its foreground below the text minimum', () => {
    const palette = variant((p) => {
      p.themes.light.badgeAlpha = 0.6
    })
    expect(failures(palette)).toContain('light badge warning')
  })

  // B0-审查-2 应修-B: the badge used to be checked over ink-1 only; #AB5109 passed there (4.58)
  // but drops to 3.98 over the hovered-row surface ink-2.
  it('fails a badge that is readable over the panel but not over the page or a hovered row', () => {
    const palette = variant((p) => {
      p.themes.light.fg.downCvd = '#AB5109'
    })
    expect(failures(palette)).toEqual(['light badge downCvd'])
  })

  // B0-审查-3 应修-8: the border used to be checked on ink-0 and ink-1 only; #808D9F is 2.90 on ink-2.
  it('fails a control border that is visible on the page and panel but not on a raised surface', () => {
    const palette = variant((p) => {
      p.themes.light.control.ruleStrong = '#808D9F'
    })
    expect(failures(palette)).toEqual(['light control border'])
  })

  it('fails a mark below 3:1 against its surface unless it is listed with its redundant encoding', () => {
    const palette = variant((p) => {
      p.themes.dark.mark.info = '#3a4658'
    })
    expect(failures(palette)).toContain('dark mark info')
    const accepted = auditPalette(audited).filter((line) => line.check === 'accepted mark warning')
    expect(accepted.map((line) => [line.theme, line.passed])).toEqual([['light', true]])
  })

  it('fails an exception that is no longer needed and refuses one for an unknown mark', () => {
    const palette = variant((p) => {
      p.themes.light.mark.warning = '#6b4a00'
    })
    expect(failures(palette)).toContain('light stale exception mark warning')
    const unknown = variant((p) => {
      p.rules.graphicContrastAccepted.push(['dark', 'nonexistent', 'x'])
    })
    expect(() => auditPalette(unknown)).toThrow('palette has no mark or text colour "nonexistent"')
  })

  it('fails on-brand text, control borders and colour-vision-safe foregrounds independently', () => {
    const palette = variant((p) => {
      p.themes.light.control.onBrand = p.themes.light.text.brand
      p.themes.light.control.ruleStrong = p.themes.light.surface.ink1
      p.themes.light.fg.downCvd = p.themes.light.mark.downCvd
    })
    expect(failures(palette)).toEqual([
      'light fg downCvd',
      'light badge downCvd',
      'light on-brand on brand',
      'light control border',
    ])
  })

  it('fails two severities that collapse under simulated colour-vision deficiency', () => {
    const palette = variant((p) => {
      p.themes.dark.mark.high = '#f45f52'
    })
    expect(failures(palette)).toContain('dark ΔE severity critical–high')
  })

  it('fails two meanings in one set that share a colour outright', () => {
    const palette = variant((p) => {
      p.themes.light.mark.drift = p.themes.light.mark.consensus
    })
    // The drift badge is now tinted with the consensus colour, which it cannot be read over on ink-2.
    expect(failures(palette)).toEqual(['light badge drift', 'light ΔE trust consensus–drift'])
  })

  it('reports accepted overlaps with their mitigation note without failing them', () => {
    const accepted = auditPalette(audited).filter((line) => line.check === 'accepted critical–down')
    expect(accepted.map((line) => [line.theme, line.passed, line.note])).toEqual([
      ['dark', true, '不进入同一组件；严重度永远带文字或图标'],
      ['light', true, '不进入同一组件；严重度永远带文字或图标'],
    ])
  })

  it('refuses a rule that names a colour the palette does not have', () => {
    const palette = variant((p) => {
      p.rules.separableSets['bogus'] = { keys: ['critical', 'nonexistent'], minDelta: 1 }
    })
    expect(() => auditPalette(palette)).toThrow('palette has no mark or text colour "nonexistent"')
  })
})
