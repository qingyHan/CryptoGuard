import { describe, expect, it } from 'vitest'
import { DATA_STATES, createDataState, dataStateFromResponse } from './dataState'

describe('dataState', () => {
  it('normalizes an unknown runtime state to loading', () => {
    expect(dataStateFromResponse([1], { source: 'api' })).toMatchObject({
      state: DATA_STATES.SUCCESS
    })
    expect(createDataState({ state: /** @type {any} */ ('unknown') }).state).toBe(
      DATA_STATES.LOADING
    )
  })

  it('applies permission, error, stale and degraded precedence consistently', () => {
    expect(
      dataStateFromResponse([1], {
        permissionDenied: true,
        errorCode: 'forbidden',
        isStale: true,
        degraded: true,
        retryable: true
      })
    ).toMatchObject({
      state: DATA_STATES.PERMISSION_DENIED,
      data: null,
      isStale: false,
      retryable: false,
      errorCode: 'forbidden'
    })
    expect(
      dataStateFromResponse([1], { errorCode: 'timeout', isStale: true, degraded: true })
    ).toMatchObject({ state: DATA_STATES.ERROR, data: [1], isStale: true })
    expect(dataStateFromResponse([1], { isStale: true, degraded: true })).toMatchObject({
      state: DATA_STATES.STALE,
      data: [1],
      isStale: true
    })
  })

  it('distinguishes success, empty and stale data', () => {
    expect(dataStateFromResponse([1]).state).toBe(DATA_STATES.SUCCESS)
    expect(dataStateFromResponse([]).state).toBe(DATA_STATES.EMPTY)
    expect(dataStateFromResponse([1], { isStale: true, source: 'cache' })).toMatchObject({
      state: DATA_STATES.STALE,
      isStale: true,
      source: 'cache'
    })
  })

  it('keeps permission failures separate from transport errors', () => {
    expect(
      dataStateFromResponse(null, { errorCode: 'forbidden', permissionDenied: true })
    ).toMatchObject({
      state: DATA_STATES.PERMISSION_DENIED,
      retryable: false
    })
    expect(dataStateFromResponse(null, { errorCode: 'timeout', retryable: true }).state).toBe(
      DATA_STATES.ERROR
    )
  })

  it('handles a permission denial without an error code and clears retained content', () => {
    expect(
      dataStateFromResponse([1], {
        permissionDenied: true,
        isStale: true,
        retryable: true
      })
    ).toMatchObject({
      state: DATA_STATES.PERMISSION_DENIED,
      data: null,
      isStale: false,
      retryable: false
    })
  })

  it('preserves provenance and distinguishes degraded data from empty data', () => {
    expect(
      dataStateFromResponse([], { degraded: true, source: 'api', updatedAt: 0 })
    ).toMatchObject({
      state: DATA_STATES.DEGRADED,
      source: 'api',
      updatedAt: 0
    })
    expect(dataStateFromResponse(0).state).toBe(DATA_STATES.SUCCESS)
    expect(dataStateFromResponse(null).state).toBe(DATA_STATES.EMPTY)
    expect(dataStateFromResponse([1], { errorCode: 'timeout', isStale: true })).toMatchObject({
      state: DATA_STATES.ERROR,
      data: [1],
      isStale: true
    })
  })
})
