import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import EvidenceCard from './EvidenceCard.vue'
import ProvenanceBadge from '@/components/ProvenanceBadge.vue'
import modelPrediction from '../../../../../crypto-api-service/src/test/resources/contracts/model-prediction.json'

const Passthrough = {
  props: ['content'],
  template: '<span class="stub" :data-content="content"><slot /></span>'
}

const stubs = {
  'el-scrollbar': Passthrough,
  'el-tag': Passthrough,
  'el-tooltip': Passthrough,
  'v-chart': { template: '<div />' }
}

const mountCard = (node) =>
  shallowMount(EvidenceCard, {
    props: {
      node: {
        nodeId: 'e-synthetic',
        nodeType: 'FEATURE',
        relevanceScore: 0.72,
        payload: { value: 'unit' },
        ...node
      }
    },
    global: { stubs }
  })

describe('EvidenceCard provenance display', () => {
  it.each([
    [0.02, '+2.00%'],
    [0, '+0.00%'],
    [-0.05, '-5.00%'],
    [1.5, '+150.00%']
  ])('renders actual case-library fractional return %s', (post_return_30m, expected) => {
    const wrapper = mountCard({ nodeType: 'CASE_HISTORY', payload: { post_return_30m } })
    expect(wrapper.text()).toContain(expected)
    wrapper.unmount()
  })
  it.each([null, '', false, -1.1, Infinity])(
    'does not invent a return for %s',
    (post_return_30m) => {
      const wrapper = mountCard({
        nodeType: 'CASE_HISTORY',
        payload: { post_return_30m, postOutcomePct: 0.2 }
      })
      expect(wrapper.text()).not.toContain('+20.00%')
      expect(wrapper.text()).not.toContain('+0.00%')
      wrapper.unmount()
    }
  )
  it.each([0, 0.23, 1])('uses the retrieved case score %s, not node importance', (similarity) => {
    const wrapper = mountCard({ nodeType: 'CASE_HISTORY', payload: { similarity } })
    expect(wrapper.vm.similarityGaugeOption.series[0].data[0].value).toBe(similarity)
    expect(wrapper.text()).toContain('L2 距离映射分数')
    wrapper.unmount()
  })

  it.each([undefined, null, '', false, -0.1, 1.1, NaN, Infinity])(
    'does not invent a case score for %s',
    (similarity) => {
      const wrapper = mountCard({ nodeType: 'CASE_HISTORY', payload: { similarity } })
      expect(wrapper.text()).toContain('相似度未知')
      expect(wrapper.vm.similarityGaugeOption).toEqual({})
      wrapper.unmount()
    }
  )

  it('renders the Java prediction contract without inventing direction, probability or return', () => {
    const wrapper = mountCard({
      nodeType: 'MODEL_PREDICTION',
      provenance: 'DERIVED',
      payload: JSON.stringify(modelPrediction)
    })
    expect(wrapper.text()).toContain('linear-candidate')
    expect(wrapper.text()).toContain('观望 (HOLD)')
    expect(wrapper.text()).toContain('0.000000')
    expect(wrapper.text()).toContain('分数语义未声明')
    expect(wrapper.text()).not.toMatch(/RandomForest|置信度|预期空间|看跌/)
    expect(wrapper.find('.pred-indicator.is-down').exists()).toBe(false)
  })

  it.each([{}, { direction: 'DOWN', confidence: 0.9 }, null, { signal: 'INVALID', score: false }])(
    'does not upgrade legacy or invalid payload %j to a model fact',
    (payload) => {
      const wrapper = mountCard({ nodeType: 'MODEL_PREDICTION', payload })
      expect(wrapper.text()).toContain('模型身份未提供')
      expect(wrapper.text()).toContain('方向未知')
      expect(wrapper.text()).not.toMatch(/50%|90%|RandomForest|看跌/)
    }
  )

  it('de-emphasizes SYNTHETIC evidence and forwards its provenance contract', () => {
    const wrapper = mountCard({ provenance: 'SYNTHETIC' })

    expect(wrapper.classes()).toContain('is-synthetic')
    const badge = wrapper.findComponent(ProvenanceBadge)
    expect(badge.exists()).toBe(true)
    expect(badge.props('value')).toBe('SYNTHETIC')
  })

  it('warns when an orderbook card uses synthetic depth', () => {
    const wrapper = mountCard({
      nodeType: 'ORDERBOOK_SNAPSHOT',
      provenance: 'SYNTHETIC',
      payload: { bids: [[100, 1]], asks: [[101, 1]] }
    })

    expect(wrapper.find('.provenance-warning').text()).toContain('合成数据')
  })

  it('shows OBSERVED provenance explicitly', () => {
    const wrapper = mountCard({ provenance: 'OBSERVED' })

    expect(wrapper.classes()).not.toContain('is-synthetic')
    expect(wrapper.findComponent(ProvenanceBadge).props('value')).toBe('OBSERVED')
  })

  it('treats missing provenance as UNKNOWN instead of inventing a source', () => {
    const wrapper = mountCard({})

    expect(wrapper.classes()).not.toContain('is-synthetic')
    expect(wrapper.findComponent(ProvenanceBadge).props('value')).toBe('UNKNOWN')
  })
})
