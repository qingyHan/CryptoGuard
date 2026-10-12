import { describe, it, expect } from 'vitest'
import {
  grossPctOf,
  costPctOf,
  netPctOf,
  confidenceOf,
  hasCostBreakdown,
  costTooltip,
  scaleToPct,
  numOrNull,
  FALLBACK_COST_PCT
} from './arbitrageCost'

// 主链行：后端已扣成本，带完整分解
const mainline = {
  source_type: 'mainline_alert',
  spread_pct: 0.25, // = net（后端 changePercent 兜底语义）
  net_spread_pct: 0.25,
  gross_spread_pct: 0.5,
  round_trip_cost_pct: 0.25,
  buy_leg_fee_pct: 0.1,
  sell_leg_fee_pct: 0.1,
  slippage_buffer_pct: 0.05,
  confidence: 0.7
}

// 独立作业行：spread_pct 是毛价差，无分解
const independent = {
  source_type: 'independent_job',
  spread_pct: 0.6
}

describe('arbitrageCost', () => {
  it('merged gross measurements retain their cost deduction instead of becoming net', () => {
    const row = { source_type: 'merged', spread_basis: 'GROSS', spread_pct: 0.6 }
    expect(grossPctOf(row)).toBe(0.6)
    expect(netPctOf(row)).toBeCloseTo(0.35)
  })
  it('grossPctOf: 主链用 gross_spread_pct，独立作业用 spread_pct', () => {
    expect(grossPctOf(mainline)).toBe(0.5)
    expect(grossPctOf(independent)).toBe(0.6)
    expect(grossPctOf({ source_type: 'mainline_alert', spread_pct: 0.3 })).toBeNull()
  })

  it('costPctOf: 有 round_trip_cost_pct 用之，否则兜底', () => {
    expect(costPctOf(mainline)).toBe(0.25)
    expect(costPctOf(independent)).toBe(FALLBACK_COST_PCT)
  })

  it('netPctOf: 主链直接用 net_spread_pct（不再二次扣费，杜绝双重扣减）', () => {
    expect(netPctOf(mainline)).toBe(0.25)
  })

  it('netPctOf: 独立作业用 毛 − 估算成本', () => {
    // 0.6 - 0.25 = 0.35
    expect(netPctOf(independent)).toBeCloseTo(0.35, 9)
  })

  it('netPctOf: 既无 net 也无 gross 时回落 spread_pct', () => {
    expect(netPctOf({ spread_pct: 0.42 })).toBe(0.42)
    expect(netPctOf({})).toBeNull()
    expect(netPctOf({ net_spread_pct: 0 })).toBe(0)
  })

  it('关键回归：净价差不被双重扣减（曾把已是净的 spread_pct 当毛再减一次费率）', () => {
    // 旧错误逻辑会得到 0.25 - 0.2 = 0.05；正确应为 0.25
    expect(netPctOf(mainline)).toBe(0.25)
    expect(netPctOf(mainline)).not.toBeCloseTo(0.05, 6)
  })

  it('hasCostBreakdown: 需同时有 gross 与 cost', () => {
    expect(hasCostBreakdown(mainline)).toBe(true)
    expect(hasCostBreakdown(independent)).toBe(false)
  })

  it('confidenceOf', () => {
    expect(confidenceOf(mainline)).toBe(0.7)
    expect(confidenceOf(independent)).toBeNull()
  })

  it('costTooltip: 列出买/卖腿费率与滑点', () => {
    expect(costTooltip(mainline)).toBe('往返成本 = 买腿费 0.100% + 卖腿费 0.100% + 滑点 0.050%')
    expect(costTooltip(independent)).toBe('往返成本')
  })

  it('scaleToPct: snake 优先；否则小数比例 ×100', () => {
    expect(scaleToPct(0.3, 0.0025)).toBe(0.3) // snake 已是百分比，优先
    expect(scaleToPct(null, 0.0025)).toBe(0.25) // 小数 → %
    expect(scaleToPct(null, null)).toBeNull()
  })

  it('numOrNull: 空值/NaN → null', () => {
    for (const value of [false, true, [], {}, ' ', Infinity, -Infinity, 'Infinity']) {
      expect(numOrNull(value)).toBeNull()
      expect(netPctOf({ spread_pct: value })).toBeNull()
      expect(hasCostBreakdown({ gross_spread_pct: value, round_trip_cost_pct: 0 })).toBe(false)
    }
    expect(numOrNull('')).toBeNull()
    expect(numOrNull(null)).toBeNull()
    expect(numOrNull('abc')).toBeNull()
    expect(numOrNull('1.5')).toBe(1.5)
    expect(numOrNull(0)).toBe(0)
  })
})
