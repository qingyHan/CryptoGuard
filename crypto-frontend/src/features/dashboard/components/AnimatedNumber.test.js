import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import AnimatedNumber from './AnimatedNumber.vue'

const originalMatchMedia = window.matchMedia

describe('AnimatedNumber', () => {
  let animationCallbacks

  beforeEach(() => {
    animationCallbacks = []
    vi.stubGlobal(
      'requestAnimationFrame',
      vi.fn((callback) => {
        animationCallbacks.push(callback)
        return animationCallbacks.length
      })
    )
    vi.stubGlobal('cancelAnimationFrame', vi.fn())
    window.matchMedia = vi.fn(() => ({ matches: false }))
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    window.matchMedia = originalMatchMedia
  })

  it('首次渲染直接显示目标值，不播放无意义的入场动画', () => {
    const wrapper = mount(AnimatedNumber, {
      props: { value: 1200, formatter: (value) => Math.round(value).toLocaleString('en-US') }
    })

    expect(wrapper.text()).toBe('1,200')
    expect(requestAnimationFrame).not.toHaveBeenCalled()
  })

  it('数据更新后在 250ms 内使用缓出曲线过渡到新值', async () => {
    const wrapper = mount(AnimatedNumber, { props: { value: 100 } })

    await wrapper.setProps({ value: 200 })
    expect(requestAnimationFrame).toHaveBeenCalledTimes(1)

    animationCallbacks.shift()(0)
    animationCallbacks.shift()(125)
    expect(wrapper.vm.displayedValue).toBeGreaterThan(100)
    expect(wrapper.vm.displayedValue).toBeLessThan(200)

    animationCallbacks.shift()(250)
    await wrapper.vm.$nextTick()
    expect(wrapper.vm.displayedValue).toBe(200)
    expect(wrapper.text()).toBe('200')
  })

  it('减少动态效果时直接更新，并在卸载时取消未完成动画', async () => {
    const reducedWrapper = mount(AnimatedNumber, { props: { value: 10 } })
    window.matchMedia = vi.fn(() => ({ matches: true }))

    await reducedWrapper.setProps({ value: 20 })
    expect(reducedWrapper.text()).toBe('20')
    expect(requestAnimationFrame).not.toHaveBeenCalled()

    window.matchMedia = vi.fn(() => ({ matches: false }))
    const animatedWrapper = mount(AnimatedNumber, { props: { value: 10 } })
    await animatedWrapper.setProps({ value: 30 })
    animatedWrapper.unmount()

    expect(cancelAnimationFrame).toHaveBeenCalled()
  })
})
