import { describe, expect, it, beforeEach, afterEach, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import LinkHealthIndicator from './LinkHealthIndicator.vue'
import { useAppStore } from '@/stores'

function sourceQuote(timestamp) {
  return {
    timestamp,
    price: 10,
    sourcePrices: { okx: 10 },
    sourceEventTimes: { okx: Date.parse(timestamp) }
  }
}

function mountIndicator(setupStore) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const store = useAppStore()
  setupStore?.(store)
  return mount(LinkHealthIndicator, { global: { plugins: [pinia] } })
}

describe('LinkHealthIndicator', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-06-11T00:00:30Z'))
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('shows POLLING when websocket is disconnected but HTTP fallback is healthy', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(false)
      store.lastDataUpdate = new Date()
    })
    expect(wrapper.text()).toContain('POLLING')
    expect(wrapper.find('.link-health').classes()).toContain('is-fallback')
  })

  it('shows OFFLINE only when both realtime and fallback channels are unavailable', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(false)
      store.systemHealth = 'offline'
    })
    expect(wrapper.text()).toContain('OFFLINE')
    expect(wrapper.find('.link-health').classes()).toContain('is-offline')
  })

  it('shows LIVE and 实时 when fresh data just arrived', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.updatePrice('BTC-USDT', sourceQuote('2026-06-11T00:00:30Z'))
    })
    expect(wrapper.text()).toContain('LIVE')
    expect(wrapper.text()).toContain('实时')
    expect(wrapper.find('.link-health').classes()).toContain('is-fresh')
  })

  it('shows seconds-ago and normal class for moderately old data', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.updatePrice('BTC-USDT', sourceQuote('2026-06-11T00:00:18Z'))
    })
    expect(wrapper.text()).toContain('12s 前')
    expect(wrapper.find('.link-health').classes()).toContain('is-normal')
  })

  it('flags stale when data older than 30s', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.updatePrice('BTC-USDT', sourceQuote('2026-06-11T00:00:00Z'))
    })
    expect(wrapper.find('.link-health').classes()).toContain('is-stale')
    expect(wrapper.text()).toContain('30s 前')
  })

  it('shows 时间未知 when no data yet', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.lastDataUpdate = null
    })
    expect(wrapper.text()).toContain('时间未知')
    expect(wrapper.find('.link-health').classes()).toContain('is-waiting')
  })

  it('does not refresh stale source timestamps just because HTTP receives another copy', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.updatePrice('BTC-USDT', sourceQuote('2026-06-10T23:59:30Z'))
      store.updatePrice('BTC-USDT', sourceQuote('2026-06-10T23:59:30Z'))
    })
    expect(wrapper.text()).toContain('1m 前')
    expect(wrapper.find('.lh-fresh').attributes('title')).toContain('0 秒前收到')
    expect(wrapper.find('.link-health').classes()).toContain('is-stale')
  })

  it('recomputes staleness as time advances (1s tick)', async () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.updatePrice('BTC-USDT', sourceQuote('2026-06-11T00:00:29Z'))
    })
    expect(wrapper.text()).toContain('1s 前')
    vi.advanceTimersByTime(5000) // +5s → 6s ago
    await wrapper.vm.$nextTick()
    expect(wrapper.text()).toContain('6s 前')
  })

  it('ages the oldest participating source even when the fusion snapshot is recomputed now', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.updatePrice('BTC-USDT', {
        ...sourceQuote('2026-06-11T00:00:30Z'),
        sourcePrices: { okx: 10, binance: 11 },
        sourceEventTimes: {
          okx: Date.parse('2026-06-10T23:59:30Z'),
          binance: Date.parse('2026-06-11T00:00:29Z')
        }
      })
    })
    expect(wrapper.text()).toContain('1m 前')
    expect(wrapper.find('.link-health').classes()).toContain('is-stale')
  })

  it.each([{}, { okx: 'invalid' }, { okx: null }])(
    'does not substitute a fresh snapshot for missing or invalid source time: %j',
    (sourceEventTimes) => {
      const wrapper = mountIndicator((store) => {
        store.setWsConnected(true)
        store.updatePrice('BTC-USDT', { ...sourceQuote('2026-06-11T00:00:30Z'), sourceEventTimes })
      })
      expect(wrapper.text()).toContain('时间未知')
      expect(wrapper.find('.link-health').classes()).toContain('is-waiting')
    }
  )

  it('reports future source clocks instead of claiming real time', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.updatePrice('BTC-USDT', sourceQuote('2026-06-11T00:01:00Z'))
    })
    expect(wrapper.text()).toContain('时钟异常')
    expect(wrapper.find('.link-health').classes()).toContain('is-stale')
  })
})
