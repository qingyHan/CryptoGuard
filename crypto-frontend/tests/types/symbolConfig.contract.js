/** @type {import('../../src/contracts/symbolConfig').SymbolConfigPage} */
const page = { records: [], total: 0, current: 1, size: 20 }
void page

/** @type {import('../../src/contracts/symbolConfig').SymbolConfig} */
const symbol = {
  id: 1,
  symbol: 'BTC-USDT',
  baseCurrency: 'BTC',
  quoteCurrency: 'USDT',
  displayName: null,
  isActive: true,
  collectEnabled: true,
  minPrice: null,
  maxPrice: null,
  pricePrecision: 2,
  createdAt: null,
  updatedAt: null
}
page.records.push(symbol)
// @ts-expect-error the backend uses isActive, not active.
symbol.active = true
// @ts-expect-error timestamps are serialized strings, not Date objects.
symbol.updatedAt = new Date()
/** @type {import('../../src/contracts/symbolConfig').SymbolConfigQuery} */
const query = { current: 1, size: 20, isActive: null }
// @ts-expect-error the backend page endpoint takes current, not page.
query.page = 1

/** @type {import('../../src/contracts/symbolConfig').SymbolConfigWrite} */
const write = { symbol: 'BTC-USDT', baseCurrency: 'BTC', quoteCurrency: 'USDT' }
/** @type {import('../../src/contracts/symbolConfig').SymbolConfigWrite} */
// @ts-expect-error write payload must contain the base currency.
const invalidWrite = { symbol: 'BTC-USDT', quoteCurrency: 'USDT' }
void write
void invalidWrite
/** @type {import('../../src/contracts/symbolConfig').SymbolCatalogSyncResult} */
const sync = { inserted: 1, updated: 2 }
sync.skipped = 0

// @ts-expect-error catalog counts are numeric.
sync.updated = '2'
