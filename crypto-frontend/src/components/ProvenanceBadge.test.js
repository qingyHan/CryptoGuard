import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ProvenanceBadge from './ProvenanceBadge.vue'

describe('ProvenanceBadge', () => {
  it.each([
    ['OBSERVED', 'is-observed', '直接观测证据'],
    ['DERIVED', 'is-derived', '由观测数据计算或推导的证据'],
    ['SYNTHETIC', 'is-synthetic', '系统合成模拟数据，非真实观测']
  ])('renders %s with a stable semantic contract', (value, className, title) => {
    const wrapper = mount(ProvenanceBadge, { props: { value } })

    expect(wrapper.classes()).toContain(className)
    expect(wrapper.text()).toContain(value)
    expect(wrapper.attributes('title')).toBe(title)
  })

  it('normalizes unknown provenance to UNKNOWN', () => {
    const wrapper = mount(ProvenanceBadge, { props: { value: 'external' } })

    expect(wrapper.text()).toContain('UNKNOWN')
    expect(wrapper.classes()).toContain('is-unknown')
  })
})
