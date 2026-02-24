/**
 * 前后端合约测试模板
 *
 * 说明：
 * 1. 建议引入 Vitest + MSW 后，将以下断言迁移为自动化用例。
 * 2. 核验点：字段命名、字段类型、空值策略、分页结构。
 *
 * 示例断言目标：
 * - /api/v2/auth/login -> { accessToken, refreshToken, tokenType, expiresIn, user }
 * - /api/v2/market/price -> { symbol, source, price, changePercent, timestamp }
 * - /api/v2/backtests/runs/{runId} -> BacktestResult 字段完整性
 */
export const contractTemplate = {
  authLogin: ['accessToken', 'refreshToken', 'tokenType', 'expiresIn', 'user'],
  marketPrice: ['symbol', 'source', 'price', 'changePercent', 'timestamp']
}
