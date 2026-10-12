// @ts-check

/** @type {import('../../src/contracts/userPreference').UserSymbolPreferences} */
const preferences = {
  selectedSymbols: ['BTC-USDT'],
  maxSelectable: 20,
  availableSymbols: [{ symbol: 'BTC-USDT', displayName: 'BTC-USDT', quoteCurrency: 'USDT' }]
}

/** @type {import('../../src/contracts/userPreference').SupportedQuoteCurrency} */
const quote = { quoteCurrency: 'USDT' }

void preferences
void quote
