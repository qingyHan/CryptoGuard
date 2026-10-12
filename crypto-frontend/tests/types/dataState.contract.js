import { createDataState, dataStateFromResponse } from '../../src/utils/dataState.js'

const result = dataStateFromResponse([{ close: 100 }], { updatedAt: 0, source: 'api' })
result.data?.[0].close.toFixed(2)

// @ts-expect-error A misspelled business field must not pass the boundary.
result.data?.[0].closingPrice
// @ts-expect-error Timestamps use epoch milliseconds, not formatted strings.
dataStateFromResponse([], { updatedAt: '2026-09-07' })
// @ts-expect-error Unknown presentation states must not enter components.
createDataState({ state: 'ready' })
// @ts-expect-error Retry policy is boolean, never a string from a form.
dataStateFromResponse([], { retryable: 'yes' })
