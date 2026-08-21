import AxeBuilder from '@axe-core/playwright'

const wcagTags = ['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']

/**
 * 对当前稳定页面执行 WCAG A/AA 自动审计。
 *
 * 调用方应先等待页面主标题、核心数据和异步弹层稳定，避免把加载中的临时 DOM
 * 当作最终产品状态。错误信息保留具体节点，便于直接定位，不使用规则白名单。
 */
export const findAccessibilityViolations = async (page) => {
  // axe may scroll an inner overflow container while inspecting off-screen
  // nodes. Auditing must not mutate the product state consumed by subsequent
  // interaction or visual assertions.
  const scrollState = await page.evaluate(() => {
    const main = document.querySelector('#main-content')
    return {
      windowX: window.scrollX,
      windowY: window.scrollY,
      mainLeft: main?.scrollLeft ?? 0,
      mainTop: main?.scrollTop ?? 0
    }
  })
  const results = await new AxeBuilder({ page }).withTags(wcagTags).analyze()
  await page.evaluate((state) => {
    window.scrollTo(state.windowX, state.windowY)
    const main = document.querySelector('#main-content')
    if (main) {
      main.scrollLeft = state.mainLeft
      main.scrollTop = state.mainTop
    }
  }, scrollState)
  return results.violations.map(({ id, impact, help, nodes }) => ({
    id,
    impact,
    help,
    nodes: nodes.map((node) => ({
      target: node.target,
      html: node.html,
      failureSummary: node.failureSummary
    }))
  }))
}

export const expectNoAccessibilityViolations = async (page, expect) => {
  expect(await findAccessibilityViolations(page)).toEqual([])
}
