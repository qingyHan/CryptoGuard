/**
 * 跨平台截图契约：固定动态时钟遮罩，关闭动画并允许极小比例的字体栅格差异。
 * 基线应在项目约定的 Chromium 环境中审批更新，Mac/Windows 本地均可复核布局回归。
 */
export const expectStableScreenshot = async (page, expect, name, options = {}) => {
  // Visual baselines always represent the top of a workbench. Playwright
  // interactions and axe can legitimately reveal controls by scrolling the
  // inner Element Plus main container, so normalize that state explicitly.
  await page.evaluate(() => {
    window.scrollTo(0, 0)
    const main = document.querySelector('#main-content')
    if (main) {
      main.scrollLeft = 0
      main.scrollTop = 0
    }
  })
  const dynamicRegions = [
    page.locator('.header-time'),
    page.locator('.banner-time'),
    page.locator('.update-time'),
    page.locator('.data-latency')
  ]
  await expect(page).toHaveScreenshot(name, {
    fullPage: true,
    animations: 'disabled',
    caret: 'hide',
    mask: dynamicRegions,
    maskColor: '#334155',
    maxDiffPixelRatio: 0.015,
    ...options
  })
}
