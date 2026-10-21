import { http } from 'msw'

import { respondWith } from './samples'

/**
 * The public market data every page that shows the sign-in scene asks for, answered by default so a
 * test that only passes through the sign-in page need not list it: BTC and ETH have prices and BTC has
 * candles; the other symbols are unknown to the backend; the market list gives each pair's 24-hour
 * figures. A test registers its own answers with
 * `server.use(...)`, which take precedence.
 */
export const marketBackdrop = [
  http.get('/api/market/list', () => respondWith('market/list.ok')),
  http.get('/api/market/price', ({ request }) => {
    const symbol = new URL(request.url).searchParams.get('symbol')
    if (symbol === 'BTC-USDT') return respondWith('market/price.btc')
    if (symbol === 'ETH-USDT') return respondWith('market/price.eth')
    return respondWith('market/price.not-found')
  }),
  http.get('/api/market/kline', ({ request }) =>
    respondWith(
      new URL(request.url).searchParams.get('symbol') === 'BTC-USDT' ? 'market/kline.btc' : 'market/kline.empty',
    ),
  ),
]
