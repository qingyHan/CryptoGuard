import { shallowMount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import RiskDecisionPanel from './RiskDecisionPanel.vue'

const makeComponent = (name) => ({
  name,
  template: '<section><slot name="header" /><slot /></section>'
})

describe('RiskDecisionPanel', () => {
  it('should render portfolio risk and pre-trade gate evidence', () => {
    const wrapper = shallowMount(RiskDecisionPanel, {
      props: {
        data: {
          symbol: 'BTC-USDT',
          decisionStatus: 'READY',
          riskLevel: 'MEDIUM',
          action: 'OPEN_LONG',
          side: 'LONG',
          confidence: 82,
          reasons: [],
          riskProfile: {
            accountEquity: 10000,
            riskPct: 1,
            stopDistanceBps: 80,
            rewardRiskRatio: 2,
            maxNotional: 5000
          },
          orderIntent: {
            positionNotional: 5000,
            positionSize: 50,
            maxLossAmount: 40,
            stopLossPrice: 99.2,
            entryPrice: 100,
            takeProfitPrice: 101.6
          },
          portfolioRisk: {
            projectedExposurePct: 50,
            valueAtRisk95: 66,
            expectedShortfall95: 82.5
          },
          preTradeGate: {
            status: 'PASS',
            allowed: true
          },
          riskConfig: {
            configVersion: 'risk-v2',
            source: 'MYSQL'
          },
          accountSnapshot: {
            available: true,
            provider: 'TEST_EXCHANGE'
          }
        }
      },
      global: {
        stubs: {
          'el-card': makeComponent('ElCard'),
          'el-tag': makeComponent('ElTag'),
          'el-progress': true
        }
      }
    })

    expect(wrapper.text()).toContain('预交易门禁')
    expect(wrapper.text()).toContain('通过')
    expect(wrapper.text()).toContain('组合敞口')
    expect(wrapper.text()).toContain('50.00%')
    expect(wrapper.text()).toContain('VaR 95')
    expect(wrapper.text()).toContain('$66.00')
    expect(wrapper.text()).toContain('risk-v2')
    expect(wrapper.text()).toContain('TEST_EXCHANGE')
  })
})
