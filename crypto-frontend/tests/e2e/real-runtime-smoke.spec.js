import { test, expect } from '@playwright/test'

test.describe('真实最小运行链路', () => {
  test.skip(process.env.REAL_RUNTIME_SMOKE !== 'true', '仅在显式连接本地真实 API 与基础设施时运行')

  test('管理员可经真实 API 登录并访问核心工作台', async ({ page }) => {
    const password = process.env.REAL_RUNTIME_ADMIN_PASSWORD
    if (!password) {
      throw new Error('REAL_RUNTIME_ADMIN_PASSWORD is required')
    }

    await page.goto('/login')
    await page.getByPlaceholder('请输入用户名').fill('admin')
    await page.getByPlaceholder('请输入密码').fill(password)
    await page.getByRole('button', { name: '进入控制台' }).click()

    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(page.getByRole('heading', { name: '运行总览' })).toBeVisible()

    await page.getByRole('link', { name: '行情中心', exact: true }).click()
    await expect(page).toHaveURL(/\/market$/)
    await expect(page.getByRole('heading', { name: '行情中心' })).toBeVisible()

    await page.getByRole('link', { name: '预警管理', exact: true }).click()
    await expect(page).toHaveURL(/\/alerts$/)
    await expect(page.getByRole('heading', { name: '预警管理' })).toBeVisible()
  })
})
