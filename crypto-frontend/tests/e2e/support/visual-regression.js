import { test } from '@playwright/test'

/**
 * 跨平台截图契约：固定动态时钟遮罩，关闭动画并允许极小比例的字体栅格差异。
 * 基线应在项目约定的 Chromium 环境中审批更新，Mac/Windows 本地均可复核布局回归。
 */
export const expectStableScreenshot = async (page, expect, name, options = {}) => {
  // 截图统一回到业务工作区顶部，不改变停靠助手内的会话滚动位置。
  await page.evaluate(() => {
    window.scrollTo(0, 0)
    const main = document.querySelector('.route-workspace')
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
  if (process.env.FRONTEND_RESPONSIVE_AUDIT === 'true') {
    const viewport = page.viewportSize()
    try {
      for (const width of [640, 768, 1024, 1280]) {
        await page.setViewportSize({ width, height: 900 })
        await expect
          .poll(
            () =>
              page.evaluate(() => {
                const nodes = [
                  document.documentElement,
                  document.body,
                  document.querySelector('#main-content'),
                  document.querySelector('.route-workspace')
                ].filter(Boolean)
                return nodes
                  .map((node) => ({
                    element: node.id || node.tagName,
                    overflow: node.scrollWidth - node.clientWidth
                  }))
                  .filter((item) => item.overflow > 2)
              }),
            { message: `${name}: layout overflow at ${width}px` }
          )
          .toEqual([])
        await page.screenshot({
          path: test.info().outputPath(`${name}-${width}.png`),
          animations: 'disabled'
        })
      }
    } catch (error) {
      const overflowing = await page.evaluate(() =>
        [...document.querySelectorAll('#main-content *')]
          .filter((node) => {
            const rect = node.getBoundingClientRect()
            return (
              rect.width > 0 &&
              rect.right > window.innerWidth + 2 &&
              !node.closest('.el-table, .el-select__popper')
            )
          })
          .slice(0, 16)
          .map((node) => ({
            tag: node.tagName,
            class: node.className,
            width: node.getBoundingClientRect().width
          }))
      )
      console.error('Responsive overflow elements', name, overflowing)
      await test
        .info()
        .attach(`${name}-overflow`, { body: await page.screenshot(), contentType: 'image/png' })
      throw error
    } finally {
      if (viewport) await page.setViewportSize(viewport)
    }
  }
}
