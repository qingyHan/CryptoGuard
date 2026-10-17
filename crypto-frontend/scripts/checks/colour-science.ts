/**
 * Colour maths for the palette audit: WCAG 2.x contrast, alpha blending, OKLab distance and
 * colour-vision-deficiency simulation (Machado, Oliveira & Fernandes 2009, severity 1.0).
 */
import { group } from '../lib/regex.ts'

type Vector = readonly [number, number, number]
type Matrix = readonly [Vector, Vector, Vector]

export type Vision = 'normal' | 'protan' | 'deutan' | 'tritan'
export const VISIONS: readonly Vision[] = ['normal', 'protan', 'deutan', 'tritan']

const CVD: Record<Exclude<Vision, 'normal'>, Matrix> = {
  protan: [
    [0.152286, 1.052583, -0.204868],
    [0.114503, 0.786281, 0.099216],
    [-0.003882, -0.048116, 1.051998],
  ],
  deutan: [
    [0.367322, 0.860646, -0.227968],
    [0.280085, 0.672501, 0.047413],
    [-0.01182, 0.04294, 0.968881],
  ],
  tritan: [
    [1.255528, -0.076749, -0.178779],
    [-0.078411, 0.930809, 0.147602],
    [0.004733, 0.691367, 0.3039],
  ],
}
const LMS_FROM_LINEAR: Matrix = [
  [0.4122214708, 0.5363325363, 0.0514459929],
  [0.2119034982, 0.6806995451, 0.1073969566],
  [0.0883024619, 0.2817188376, 0.6299787005],
]
const OKLAB_FROM_LMS: Matrix = [
  [0.2104542553, 0.793617785, -0.0040720468],
  [1.9779984951, -2.428592205, 0.4505937099],
  [0.0259040371, 0.7827717662, -0.808675766],
]

function multiply(matrix: Matrix, vector: Vector): Vector {
  const [x, y, z] = vector
  const row = ([a, b, c]: Vector): number => a * x + b * y + c * z
  return [row(matrix[0]), row(matrix[1]), row(matrix[2])]
}

export function parseHex(hex: string): Vector {
  const match = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(hex)
  if (match === null) throw new Error(`not a #rrggbb colour: ${hex}`)
  const channel = (index: number): number => Number.parseInt(group(match, index), 16) / 255
  return [channel(1), channel(2), channel(3)]
}

function toLinear(channel: number): number {
  return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4
}

function linearRgb(hex: string): Vector {
  const [r, g, b] = parseHex(hex)
  return [toLinear(r), toLinear(g), toLinear(b)]
}

export function relativeLuminance(hex: string): number {
  const [r, g, b] = linearRgb(hex)
  return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

export function contrastRatio(a: string, b: string): number {
  const la = relativeLuminance(a)
  const lb = relativeLuminance(b)
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05)
}

/** Composites `foreground` at `alpha` over an opaque `background`, in gamma-encoded sRGB like CSS color-mix(in srgb). */
export function blend(foreground: string, background: string, alpha: number): string {
  const [fr, fg, fb] = parseHex(foreground)
  const [br, bg, bb] = parseHex(background)
  const mix = (front: number, back: number): number => front * alpha + back * (1 - alpha)
  const mixed = [mix(fr, br), mix(fg, bg), mix(fb, bb)]
  return `#${mixed
    .map((channel) =>
      Math.round(channel * 255)
        .toString(16)
        .padStart(2, '0'),
    )
    .join('')}`
}

function oklab(linear: Vector): Vector {
  const [l, m, s] = multiply(LMS_FROM_LINEAR, linear)
  return multiply(OKLAB_FROM_LMS, [Math.cbrt(l), Math.cbrt(m), Math.cbrt(s)])
}

function clamp(value: number): number {
  return Math.min(1, Math.max(0, value))
}

/** Applies the Machado CVD matrix to a linear-light RGB triple, clamped to the displayable range. */
export function simulate(linear: Vector, vision: Vision): Vector {
  if (vision === 'normal') return linear
  const [r, g, b] = multiply(CVD[vision], linear)
  return [clamp(r), clamp(g), clamp(b)]
}

/** Euclidean OKLab distance × 100 between two colours as seen with the given vision. */
export function perceivedDistance(a: string, b: string, vision: Vision): number {
  const [l1, a1, b1] = oklab(simulate(linearRgb(a), vision))
  const [l2, a2, b2] = oklab(simulate(linearRgb(b), vision))
  return Math.hypot(l1 - l2, a1 - a2, b1 - b2) * 100
}
