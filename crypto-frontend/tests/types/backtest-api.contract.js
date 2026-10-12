import {
  createBacktestRun,
  runBacktest,
  runMACDBacktest,
  runRSIBacktest
} from '../../src/api/backtest'

createBacktestRun({ symbol: 'BTC-USDT', startTime: 1, endTime: 2 }).then((created) => {
  /** @type {string} */
  const id = created.runId
  id.toUpperCase()
  // @ts-expect-error validated run IDs are strings, never numbers
  created.runId = 1
})

/** @type {import('../../src/contracts/backtest').BacktestCreatePayload} */
// @ts-expect-error a validated creation result must contain its run ID
const missingRunId = {}
void missingRunId

// Compile-only assertions: never imported by the application or runtime tests.
for (const run of [createBacktestRun, runBacktest, runMACDBacktest, runRSIBacktest]) {
  run({ symbol: 'BTC-USDT', startTime: 1, endTime: 2 })
  run({
    symbol: 'BTC-USDT',
    startTime: 1,
    endTime: 2,
    initialCash: 25000,
    strategyParams: { fastPeriod: 8 }
  })
  // @ts-expect-error the backend uses millisecond numbers, not ISO strings
  run({ symbol: 'BTC-USDT', startTime: '2026-01-01', endTime: 2 })
  // @ts-expect-error UI initialCapital is not the transport field initialCash
  run({ symbol: 'BTC-USDT', startTime: 1, endTime: 2, initialCapital: 25000 })
  // @ts-expect-error strategy parameters belong in strategyParams
  run({ symbol: 'BTC-USDT', startTime: 1, endTime: 2, fastPeriod: 8 })
  // @ts-expect-error required timestamps must not be bypassed by convenience APIs
  run({ symbol: 'BTC-USDT' })
}
