// @ts-check

/** @type {import('../../src/contracts/backtest').BacktestRunParams} */
const invalidBacktest = {
  symbol: 'BTC-USDT',
  startTime: 1,
  endTime: 2,
  interval: '1m',
  // @ts-expect-error data source is a closed protocol value
  dataSource: 'UNKNOWN',
  engineMode: 'BAR',
  initialCash: 10000
}

/** @type {import('../../src/contracts/strategy').StrategyWrite} */
// @ts-expect-error strategyName is required by the write contract
const invalidStrategy = {
  strategyType: 'PRICE_SPIKE',
  symbols: 'BTC-USDT',
  parameters: {},
  enabled: true
}

/** @type {import('../../src/contracts/paperTrading').PaperTradingBar} */
// @ts-expect-error close is required for a paper-trading bar
const invalidBar = { open: 100, signal: 'HOLD' }

/** @type {import('../../src/contracts/monitor').SourceHealth} */
// @ts-expect-error global coverage is numeric, not a status string
const invalidSourceHealth = { globalCoverage: '100%' }

void invalidBacktest
void invalidStrategy
void invalidBar
void invalidSourceHealth
