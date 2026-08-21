import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import EvidenceCard from './EvidenceCard.vue'
import ProvenanceBadge from '@/components/ProvenanceBadge.vue'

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
  it('de-emphasizes SYNTHETIC evidence and forwards its provenance contract', () => {
    const wrapper = mountCard({ provenance: 'SYNTHETIC' })

    expect(wrapper.classes()).toContain('is-synthetic')
    const badge = wrapper.findComponent(ProvenanceBadge)
    expect(badge.exists()).toBe(true)
    expect(badge.props('value')).toBe('SYNTHETIC')
  })

  it('shows OBSERVED provenance explicitly', () => {
    const wrapper = mountCard({ provenance: 'OBSERVED' })

    expect(wrapper.classes()).not.toContain('is-synthetic')
    expect(wrapper.findComponent(ProvenanceBadge).props('value')).toBe('OBSERVED')
  })

  it('treats missing provenance as OBSERVED for backward compatibility', () => {
    const wrapper = mountCard({})

    expect(wrapper.classes()).not.toContain('is-synthetic')
    expect(wrapper.findComponent(ProvenanceBadge).props('value')).toBe('OBSERVED')
  })
})
