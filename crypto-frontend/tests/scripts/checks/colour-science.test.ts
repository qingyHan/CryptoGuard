import { describe, expect, it } from 'vitest'

import {
  blend,
  contrastRatio,
  parseHex,
  perceivedDistance,
  relativeLuminance,
  simulate,
} from '../../../scripts/checks/colour-science.ts'

describe('colour science', () => {
  it('computes WCAG contrast at the known extremes and a published reference pair', () => {
    expect(contrastRatio('#000000', '#ffffff')).toBeCloseTo(21, 5)
    expect(contrastRatio('#777777', '#777777')).toBe(1)
    // WebAIM reference: #767676 on white is 4.54:1.
    expect(contrastRatio('#767676', '#ffffff')).toBeCloseTo(4.54, 2)
    expect(contrastRatio('#ffffff', '#767676')).toBe(contrastRatio('#767676', '#ffffff'))
  })

  it('uses the sRGB transfer curve on both sides of its linear segment', () => {
    expect(relativeLuminance('#0a0a0a')).toBeCloseTo(10 / 255 / 12.92, 8)
    expect(relativeLuminance('#808080')).toBeCloseTo(0.2158605, 6)
  })

  it('blends like color-mix in sRGB', () => {
    expect(blend('#ffffff', '#000000', 0.5)).toBe('#808080')
    expect(blend('#ff0000', '#0000ff', 0)).toBe('#0000ff')
    expect(blend('#ff0000', '#0000ff', 1)).toBe('#ff0000')
  })

  it('measures OKLab distance: zero for identical colours, 100 between black and white', () => {
    expect(perceivedDistance('#336699', '#336699', 'normal')).toBe(0)
    expect(perceivedDistance('#000000', '#ffffff', 'normal')).toBeCloseTo(100, 1)
  })

  it('applies each deficiency matrix column-wise to linear RGB (Machado 2009, severity 1)', () => {
    // Pure linear red picks out the first column of each matrix; a transposed matrix would not.
    expect(simulate([1, 0, 0], 'protan')).toEqual([0.152286, 0.114503, 0])
    expect(simulate([1, 0, 0], 'deutan')).toEqual([0.367322, 0.280085, 0])
    expect(simulate([0, 0, 1], 'tritan')).toEqual([0, 0.147602, 0.3039])
    expect(simulate([0.2, 0.4, 0.6], 'normal')).toEqual([0.2, 0.4, 0.6])
  })

  it('makes a red–green pair far closer for protanopia than for normal vision', () => {
    const normal = perceivedDistance('#ff0000', '#00a000', 'normal')
    expect(perceivedDistance('#ff0000', '#00a000', 'protan')).toBeLessThan(normal / 2)
  })

  it('rejects anything but #rrggbb', () => {
    expect(() => parseHex('#fff')).toThrow('not a #rrggbb colour: #fff')
    expect(() => parseHex('red')).toThrow('not a #rrggbb colour: red')
  })
})
