import { shallowMount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import OnChainExchangeFlowPanel from './OnChainExchangeFlowPanel.vue'

const makeComponent = (name) => ({
  name,
  template: '<section><slot name="header" /><slot /></section>'
})

describe('OnChainExchangeFlowPanel', () => {
  it('should render exchange flow summary and recent evidence', () => {
    const wrapper = shallowMount(OnChainExchangeFlowPanel, {
      props: {
        flow: {
          status: 'READY',
          recentHours: 72,
          summary: {
            status: 'READY',
            netflow_usd: 1250000,
            inflow_usd: 2000000,
            outflow_usd: 750000,
            whale_count: 3,
            latest_signal: 'EXCHANGE_INFLOW'
          },
          labelCoverage: {
            label_coverage: 0.83,
            labeled_transfer_ratio: 0.91
          },
          evidenceScore: {
            grade: 'STRONG',
            score: 87.65
          },
          items: [
            {
              window_start: '2026-04-30 12:00:00',
              netflow_signal: 'EXCHANGE_INFLOW',
              netflow_usd: 1250000,
              top_chain: 'ethereum',
              confidence: 0.86
            }
          ]
        }
      },
      global: {
        stubs: {
          'el-card': makeComponent('ElCard'),
          'el-tag': makeComponent('ElTag'),
          'el-table': makeComponent('ElTable'),
          'el-table-column': true,
          'el-empty': true
        }
      }
    })

    expect(wrapper.text()).toContain('链上交易所流向')
    expect(wrapper.text()).toContain('+$1.25M')
    expect(wrapper.text()).toContain('EXCHANGE_INFLOW')
    expect(wrapper.text()).toContain('巨鲸转账')
    expect(wrapper.text()).toContain('STRONG')
    expect(wrapper.text()).toContain('83.0%')
    expect(wrapper.text()).toContain('87.65')
  })
})
