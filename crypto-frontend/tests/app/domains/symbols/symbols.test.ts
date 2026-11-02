import { describe, expect, it } from 'vitest'

import {
  draftErrors,
  draftFromCandidate,
  draftOf,
  EMPTY_DRAFT,
  exchangesText,
  importGroups,
  outcomeText,
  priceStep,
  symbolAddressOf,
  symbolSearchOf,
  syncErrors,
  DEFAULT_SYNC,
  type Candidate,
} from '@/domains/symbols'
import { candidateParams, configuredParams } from '@/domains/symbols/model/address'
import {
  candidatesFrom,
  candidateStatusFrom,
  exchangesOf,
  quoteCurrenciesFrom,
} from '@/domains/symbols/model/candidate'
import { collectableCountFrom, symbolPageFrom } from '@/domains/symbols/model/config'
import { draftBody } from '@/domains/symbols/model/draft'
import { importBody, importOutcomeFrom, joinOutcomes } from '@/domains/symbols/model/import'
import { syncBody, syncOutcomeFrom } from '@/domains/symbols/model/sync'
import { sample, type SampleName } from '@test/fixtures/samples'

/** The `data` of a sample. */
function dataOf(name: SampleName): unknown {
  const { body } = sample(name)
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError(`${name} has no data.`)
  return body.data
}

const pageWith = (fields: Record<string, unknown>): unknown => ({
  current: 1,
  size: 20,
  records: [],
  total: 0,
  ...fields,
})

const candidate = (fields: Partial<Candidate> = {}): Candidate => ({
  symbol: 'BNB-BTC',
  baseCurrency: 'BNB',
  quoteCurrency: 'BTC',
  enabled: true,
  activeExchanges: ['binance'],
  allExchanges: ['binance', 'okx'],
  ...fields,
})

describe('symbols · reading', () => {
  it('reads the captured page: four pairs, all enabled and collected', () => {
    const page = symbolPageFrom(dataOf('symbols/page.captured'))
    expect(page.total).toBe(4)
    expect(page.rows).toHaveLength(4)
    expect(page.rows.find((row) => row.symbol === 'BTC-USDT')).toMatchObject({
      id: 1,
      displayName: '比特币/USDT',
      isActive: true,
      collectEnabled: true,
      minPrice: 10_000,
      maxPrice: 150_000,
      pricePrecision: 2,
      createdAt: Date.parse('2026-10-16T15:08:56Z'),
    })
    expect(collectableCountFrom(dataOf('symbols/collectable.captured'))).toBe(4)
  })

  it('refuses a page whose rows or total are not what they say [E-Y7-17→M75] [E-Y7-19]', () => {
    for (const data of [null, pageWith({ records: null }), pageWith({ records: [1] })]) {
      expect(() => symbolPageFrom(data)).toThrow(TypeError)
    }
    for (const total of [-1, 1.5, null, '', ' ', 'abc', true, 2 ** 53]) {
      expect(() => symbolPageFrom(pageWith({ total }))).toThrow('total')
    }
    expect(() => collectableCountFrom({})).toThrow(TypeError)
  })

  it('keeps readable rows, reads a total written as text, and takes an empty page as empty [E-Y7-18] [E-Y7-20]', () => {
    const data = pageWith({ total: '1', records: [{ id: 9, symbol: 'XRP-USDT' }, { symbol: 'NO-ID' }] })
    const before = JSON.stringify(data)
    expect(symbolPageFrom(data)).toEqual({
      total: 1,
      rows: [expect.objectContaining({ id: 9, symbol: 'XRP-USDT', isActive: undefined, collectEnabled: undefined })],
    })
    expect(JSON.stringify(data)).toBe(before)
    expect(symbolPageFrom(pageWith({}))).toEqual({ total: 0, rows: [] })
  })

  it('reads candidates, keeping the active and the listing exchanges apart', () => {
    const candidates = candidatesFrom(dataOf('symbols/candidates.captured'))
    expect(candidates).toHaveLength(9)
    expect(candidates[0]).toMatchObject({ symbol: 'BNB-BTC', quoteCurrency: 'BTC', enabled: true })
    expect(candidates[0]?.allExchanges).toHaveLength(3)
    expect(candidatesFrom([{ symbol: 'A-B', exchanges: ['okx'] }, { name: 'none' }])).toEqual([
      expect.objectContaining({ symbol: 'A-B', allExchanges: ['okx'], activeExchanges: [] }),
    ])
    expect(() => candidatesFrom({})).toThrow(TypeError)
    expect(quoteCurrenciesFrom(dataOf('symbols/quotes.captured'))[0]).toEqual({
      quoteCurrency: 'BTC',
      symbolCount: 3,
      exchangeCount: 3,
    })
    expect(candidateStatusFrom(dataOf('symbols/candidate-status.ok'))).toBe(false)
    expect(() => candidateStatusFrom({ enabled: 'false' })).toThrow(TypeError)
  })

  it('reads exchanges from a list only, and writes them with slashes [E-Y7-23] [E-Y7-24]', () => {
    for (const value of [null, undefined, { okx: true }, 'okx']) expect(exchangesOf(value)).toEqual([])
    expect(exchangesOf([' okx ', '', 3, 'binance'])).toEqual(['okx', 'binance'])
    expect(exchangesText(['OKX', 'Binance'])).toBe('OKX/Binance')
  })
})

describe('symbols · the form', () => {
  it('requires the pair and its currencies, and a lower price not above the upper [E-Y7-29]', () => {
    expect(draftErrors(EMPTY_DRAFT)).toEqual({
      symbol: '请输入交易对符号',
      baseCurrency: '请输入基础货币',
      quoteCurrency: '请输入计价货币',
    })
    const draft = { ...EMPTY_DRAFT, symbol: 'btc-usdt', baseCurrency: 'BTC', quoteCurrency: 'USDT' }
    expect(draftErrors(draft)).toEqual({})
    expect(draftErrors({ ...draft, minPrice: '200', maxPrice: '100' })).toEqual({
      maxPrice: '最小价格不能大于最大价格',
    })
    expect(draftErrors({ ...draft, minPrice: '-1', pricePrecision: '9', symbol: '???' })).toEqual({
      symbol: '交易对格式应为 BTC-USDT',
      minPrice: '最小价格须为非负数',
      pricePrecision: '价格精度须为 0–8 的整数',
    })
  })

  it('sends the pair normalised, currencies upper case, an empty price as no limit', () => {
    const draft = {
      ...EMPTY_DRAFT,
      symbol: 'ethusdt',
      baseCurrency: 'eth',
      quoteCurrency: 'usdt',
      minPrice: '0',
      maxPrice: '',
    }
    expect(draftBody(draft)).toEqual({
      symbol: 'ETH-USDT',
      baseCurrency: 'ETH',
      quoteCurrency: 'USDT',
      displayName: null,
      isActive: true,
      collectEnabled: true,
      minPrice: 0,
      maxPrice: null,
      pricePrecision: 2,
    })
  })

  it('fills the form from a candidate without keeping an earlier candidate’s currency, and edits from the stored pair', () => {
    const first = draftFromCandidate(EMPTY_DRAFT, candidate())
    expect(first).toMatchObject({
      symbol: 'BNB-BTC',
      baseCurrency: 'BNB',
      quoteCurrency: 'BTC',
      displayName: 'BNB-BTC',
    })
    const second = draftFromCandidate(
      first,
      candidate({ symbol: 'SOL-ETH', baseCurrency: undefined, quoteCurrency: undefined }),
    )
    expect(second).toMatchObject({
      symbol: 'SOL-ETH',
      baseCurrency: 'SOL',
      quoteCurrency: 'ETH',
      displayName: 'BNB-BTC',
    })
    const [stored] = symbolPageFrom(dataOf('symbols/page.captured')).rows
    if (stored === undefined) throw new TypeError('No row.')
    expect(draftOf(stored)).toMatchObject({ symbol: stored.symbol, pricePrecision: '2', isActive: true })
    expect(priceStep('2')).toBe('0.01')
    expect(priceStep('0')).toBe('1')
    expect(priceStep('x')).toBe('any')
  })
})

describe('symbols · the form with values missing', () => {
  it('opens a pair the backend stores sparsely with empty fields and both switches off', () => {
    expect(
      draftOf({
        id: 7,
        symbol: 'XRP-USDT',
        displayName: undefined,
        baseCurrency: undefined,
        quoteCurrency: undefined,
        isActive: undefined,
        collectEnabled: undefined,
        minPrice: undefined,
        maxPrice: undefined,
        pricePrecision: undefined,
        createdAt: undefined,
      }),
    ).toEqual({
      symbol: 'XRP-USDT',
      baseCurrency: '',
      quoteCurrency: '',
      displayName: '',
      isActive: false,
      collectEnabled: false,
      minPrice: '',
      maxPrice: '',
      pricePrecision: '',
    })
  })

  it('reports a negative upper price and a missing precision, and keeps an unreadable pair as typed', () => {
    const draft = { ...EMPTY_DRAFT, symbol: 'BTC-USDT', baseCurrency: 'BTC', quoteCurrency: 'USDT' }
    expect(draftErrors({ ...draft, maxPrice: '-5', pricePrecision: ' ' })).toEqual({
      maxPrice: '最大价格须为非负数',
      pricePrecision: '价格精度须为 0–8 的整数',
    })
    expect(draftBody({ ...draft, symbol: ' ??? ', displayName: ' Bitcoin ' })).toMatchObject({
      symbol: '???',
      displayName: 'Bitcoin',
    })
  })
})

describe('symbols · import and sync', () => {
  it('groups chosen candidates by quote currency, one request each, and names those it cannot send', () => {
    expect(
      importGroups([
        candidate(),
        candidate({ symbol: 'ETH-BTC' }),
        candidate({ symbol: 'SOL-USDC', quoteCurrency: 'usdc' }),
        candidate({ symbol: 'ODD', quoteCurrency: undefined }),
        candidate(),
      ]),
    ).toEqual({
      groups: [
        { quoteCurrency: 'BTC', symbols: ['BNB-BTC', 'ETH-BTC'] },
        { quoteCurrency: 'USDC', symbols: ['SOL-USDC'] },
      ],
      unsendable: ['ODD'],
    })
    expect(importBody({ quoteCurrency: 'BTC', symbols: ['BNB-BTC'] })).toEqual({
      symbols: ['BNB-BTC'],
      quoteCurrency: 'BTC',
      isActive: true,
      collectEnabled: true,
    })
  })

  it('keeps what was imported, skipped and refused, with the reason, and refuses an answer that does not add up', () => {
    const outcome = importOutcomeFrom(dataOf('symbols/import.ok'))
    expect(outcome.imported).toEqual(['BNB-BTC'])
    expect(outcome.skipped).toEqual(['ETH-BTC'])
    expect([...outcome.invalid]).toEqual([['SOL-BTC', '映射中心不存在该交易对，无法保证真实数据来源']])
    expect(outcomeText(joinOutcomes([outcome, outcome]))).toContain('SOL-BTC\t无效：映射中心不存在该交易对')
    expect(() => importOutcomeFrom({ importedCount: 2, importedSymbols: ['A'] })).toThrow('counts')
    expect(() => importOutcomeFrom([])).toThrow(TypeError)
  })

  it('checks the sync’s choices and reads its outcome per exchange, with the reason one failed', () => {
    expect(syncErrors(DEFAULT_SYNC)).toEqual({})
    expect(syncErrors({ exchanges: [], quoteCurrencies: [], limit: '5001' })).toEqual({
      exchanges: '请至少选择一个交易所',
      quoteCurrencies: '请至少选择一种计价货币',
      limit: '每个交易所的上限须为 1–5000 的整数',
    })
    expect(syncBody(DEFAULT_SYNC)).toEqual({
      exchanges: ['okx', 'binance', 'bybit'],
      quoteCurrencies: ['USDT', 'USDC'],
      limit: 2000,
    })
    const outcome = syncOutcomeFrom(dataOf('symbols/sync.ok'))
    expect(outcome).toMatchObject({ inserted: 12, updated: 30, skipped: 1800, invalid: 2 })
    expect(outcome.exchanges.find((each) => each.exchange === 'bybit')?.error).toBe('connect timed out')
    expect(outcome.exchanges.find((each) => each.exchange === 'okx')?.error).toBeUndefined()
    expect(() => syncOutcomeFrom('done')).toThrow(TypeError)
  })
})

describe('symbols · address', () => {
  it('reads the address leniently and asks the backend for exactly the conditions', () => {
    const address = symbolAddressOf({
      view: 'candidates',
      q: ' btc ',
      status: 'inactive',
      page: '3',
      size: '50',
      ck: 'sol',
      quote: 'usdc',
      min: '2',
      scope: 'all',
    })
    expect(address).toEqual({
      view: 'candidates',
      configured: { keyword: 'BTC', status: 'inactive', page: 3, size: 50 },
      candidates: { keyword: 'SOL', quoteCurrency: 'USDC', minExchanges: 2, onlyMissing: false },
    })
    expect(configuredParams(address.configured)).toEqual({ current: '3', size: '50', symbol: 'BTC', isActive: 'false' })
    expect(candidateParams(address.candidates)).toEqual({
      onlyMissing: 'false',
      enabledOnly: 'false',
      minExchangeCount: '2',
      keyword: 'SOL',
      quoteCurrency: 'USDC',
    })
    const plain = symbolAddressOf({ view: 'x', page: '0', size: '7', min: '9', quote: '!!' })
    expect(plain.view).toBe('configured')
    expect(plain.configured).toEqual({ keyword: undefined, status: undefined, page: 1, size: 20 })
    expect(plain.candidates).toEqual({
      keyword: undefined,
      quoteCurrency: undefined,
      minExchanges: 1,
      onlyMissing: true,
    })
    expect(Object.values(symbolSearchOf(plain)).every((value) => value === undefined)).toBe(true)
  })
})
