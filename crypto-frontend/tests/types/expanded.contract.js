// @ts-check

/** @type {import('../../src/contracts/backtest').BacktestRunParams} */
const backtest = {
  symbol: 'BTC-USDT',
  startTime: Date.now() - 3600000,
  endTime: Date.now(),
  interval: '1m',
  dataSource: 'KLINE',
  engineMode: 'BAR',
  initialCash: 10000
}
/** @type {import('../../src/contracts/strategy').StrategyWrite} */
const strategy = {
  strategyName: 'Spike',
  strategyType: 'PRICE_SPIKE',
  symbols: 'BTC-USDT',
  parameters: {},
  enabled: true
}
/** @type {import('../../src/contracts/cognition').ChatRequest} */
const chat = {
  sessionId: 'session-1',
  symbol: 'BTC-USDT',
  message: 'review',
  requestId: 'request-1'
}
/** @type {import('../../src/contracts/paperTrading').PaperTradingBar} */
const bar = { open: 100, close: 101, signal: 'HOLD' }
/** @type {import('../../src/contracts/market').FusedPriceResult} */
const price = { price: 100, sourcePrices: { okx: 100 }, sourceWeights: { okx: 1 }, confidence: 1 }
/** @type {import('../../src/contracts/monitor').SourceHealth} */
const sourceHealth = {
  status: 'HEALTHY',
  globalCoverage: 1,
  degradedSymbols: 0,
  activeSymbols: 4,
  connectedSources: ['okx']
}
/** @type {import('../../src/contracts/monitor').DqSnapshot} */
const dq = { avgScore: 0.98 }

void backtest
void strategy
void chat
void bar
void price
void sourceHealth
void dq
