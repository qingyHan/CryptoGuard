import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import EvidenceCard from './EvidenceCard.vue'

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
  it('de-emphasizes SYNTHETIC evidence with a warning badge and tooltip', () => {
    const wrapper = mountCard({ provenance: 'SYNTHETIC' })

    expect(wrapper.classes()).toContain('is-synthetic')
    const badge = wrapper.find('.provenance-badge')
    expect(badge.exists()).toBe(true)
    expect(badge.text()).toContain('SYNTHETIC')
    expect(badge.attributes('title')).toBe('系统合成模拟数据，非真实观测')
    expect(wrapper.find('.stub[data-content="系统合成模拟数据，非真实观测"]').exists()).toBe(true)
  })

  it('keeps OBSERVED evidence visually normal', () => {
    const wrapper = mountCard({ provenance: 'OBSERVED' })

    expect(wrapper.classes()).not.toContain('is-synthetic')
    expect(wrapper.find('.provenance-badge').exists()).toBe(false)
  })

  it('treats missing provenance as OBSERVED for backward compatibility', () => {
    const wrapper = mountCard({})

    expect(wrapper.classes()).not.toContain('is-synthetic')
    expect(wrapper.find('.provenance-badge').exists()).toBe(false)
  })
})
