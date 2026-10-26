import { describe, expect, it } from 'vitest'

import { readJson } from '../../../scripts/lib/json.ts'
import { auditPalette } from '../../../scripts/checks/palette-audit.ts'
import { paletteSchema, type Palette } from '../../../scripts/checks/palette.ts'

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
    expect(failures(palette)).toContain('light badge critical')
  })

  // #7E6010 reads as text on the panels themselves, but not on its own tint laid over the page or a hovered row.
  it('fails a badge that is readable over the panel but not over the page or a hovered row', () => {
    const palette = variant((p) => {
      p.themes.light.fg.downCvd = '#7E6010'
    })
    expect(failures(palette)).toEqual(['light badge downCvd'])
  })

  // #808D9F is visible on ink-0 and ink-1 but only 2.90 on ink-2.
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

  it('fails a solid badge whose label does not read on its own fill', () => {
    const palette = variant((p) => {
      p.themes.dark.onMark.warning = p.themes.dark.mark.warning
    })
    expect(failures(palette)).toEqual(['dark solid badge warning'])
  })

  it('fails a primary button whose label or fill does not stand out', () => {
    const palette = variant((p) => {
      p.themes.light.control.onAccent = p.themes.light.surface.ink2
      p.themes.light.control.accent = p.themes.light.surface.ink2
    })
    expect(failures(palette)).toEqual(['light on-accent on accent', 'light accent fill'])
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
    // Drift now also clears 3:1 as the consensus colour, so its contrast exception goes stale as well, and
    // drift's dark label no longer reads on that darker fill.
    expect(failures(palette)).toEqual([
      'light stale exception mark drift',
      'light solid badge drift',
      'light ΔE trust consensus–drift',
    ])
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
