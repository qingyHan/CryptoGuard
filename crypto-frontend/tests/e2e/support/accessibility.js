import AxeBuilder from '@axe-core/playwright'

const wcagTags = ['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']

/**
 * 对当前稳定页面执行 WCAG A/AA 自动审计。
 *
 * 调用方应先等待页面主标题、核心数据和异步弹层稳定，避免把加载中的临时 DOM
 * 当作最终产品状态。错误信息保留具体节点，便于直接定位，不使用规则白名单。
 */
export const findAccessibilityViolations = async (page) => {
  // 审计可能滚动业务工作区；恢复该位置，避免影响后续交互或截图断言。
  const scrollState = await page.evaluate(() => {
    const main = document.querySelector('.route-workspace')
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
    const main = document.querySelector('.route-workspace')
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
