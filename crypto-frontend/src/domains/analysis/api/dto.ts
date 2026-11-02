/**
 * The signal and level responses, passed on field by field for the models to read; only the outer
 * shape is checked here.
 */

function fieldOf(value: object, name: string): unknown {
  return name in value ? Object.getOwnPropertyDescriptor(value, name)?.value : undefined
}

/** The model signals response: `items`, a list, and the timeframe the backend actually used. */
export function signalListOf(data: unknown): { timeframe: unknown; items: unknown[] } {
  if (typeof data !== 'object' || data === null) throw new TypeError('The signal response is not an object.')
  const items = fieldOf(data, 'items')
  if (!Array.isArray(items)) throw new TypeError('The signal response has no list of signals.')
  return { timeframe: fieldOf(data, 'timeframe'), items }
}

/** The levels response, an object of named prices. */
export function levelFieldsOf(data: unknown): (name: string) => unknown {
  if (typeof data !== 'object' || data === null) throw new TypeError('The levels response is not an object.')
  return (name) => fieldOf(data, name)
}
