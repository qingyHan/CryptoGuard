import { describe, expect, it } from 'vitest'

import { isAllowed, topics } from '@/shared/lib/realtime'

const analyst = { tenantId: 7, userId: 23, roles: ['ROLE_USER'] }
const scope = { tenantId: 7, userId: 23 }

describe('realtime topics', () => {
  it('builds every destination the application uses, each one allowed for its own user [A-R7-10]', () => {
    const destinations = [
      topics.alerts(),
      topics.alerts(scope),
      topics.alerts(scope, true),
      topics.alertBrief(),
      topics.alertBrief(scope),
      topics.alertBrief(scope, true),
      topics.price('BTC-USDT'),
      topics.arbitrage(),
      topics.arbitrage(scope),
      topics.dqQuarantine(),
      topics.dqQuarantineOf('BTC-USDT'),
      topics.dqIncident(),
      topics.system(),
      topics.notifications(),
    ]
    expect(destinations).toEqual([
      '/topic/alerts',
      '/topic/tenant/7/alerts',
      '/topic/tenant/7/user/23/alerts',
      '/topic/alert-brief',
      '/topic/tenant/7/alert-brief',
      '/topic/tenant/7/user/23/alert-brief',
      '/topic/price/BTC-USDT',
      '/topic/arbitrage',
      '/topic/tenant/7/arbitrage',
      '/topic/dq-quarantine',
      '/topic/dq-quarantine/BTC-USDT',
      '/topic/dq-quarantine/incident',
      '/topic/system',
      '/user/queue/notifications',
    ])
    expect(destinations.filter((destination) => !isAllowed(destination, analyst))).toEqual([])
  })

  it('falls back to the public destination for a user without a tenant', () => {
    expect(topics.alerts({ tenantId: null, userId: 23 }, true)).toBe('/topic/alerts')
    expect(topics.arbitrage({ tenantId: null, userId: 23 })).toBe('/topic/arbitrage')
  })
})

describe('isAllowed mirrors the backend’s subscription rule', () => {
  it.each([
    ['another tenant', '/topic/tenant/8/alerts'],
    ['another user', '/topic/tenant/7/user/24/alerts'],
    ['a tenant topic the backend does not scope', '/topic/tenant/7/dq-quarantine'],
    ['a tenant path that is too short', '/topic/tenant/7'],
    ['a user path that is too short', '/topic/tenant/7/user/23'],
    ['an admin topic for a non-admin', '/topic/admin/settings'],
    ['another user queue', '/user/queue/errors'],
    ['an unknown topic', '/topic/secrets'],
    ['a destination outside /topic', '/app/send'],
  ])('refuses %s', (_label, destination) => {
    expect(isAllowed(destination, analyst)).toBe(false)
  })

  it('allows an admin topic to an admin, public sub-paths, and /topic/public/**', () => {
    expect(isAllowed('/topic/admin/settings', { ...analyst, roles: ['ROLE_ADMIN'] })).toBe(true)
    expect(isAllowed('/topic/price/BTC-USDT', analyst)).toBe(true)
    expect(isAllowed('/topic/public/anything', analyst)).toBe(true)
  })

  it.each(['/topic/market', '/topic/market/BTC-USDT', '/topic/dq', '/topic/notification', '/topic/heartbeat'])(
    'refuses %s, which nothing publishes to [FR-33→M99]',
    (destination) => {
      expect(isAllowed(destination, analyst)).toBe(false)
    },
  )

  it('refuses every tenant destination to a user without a tenant', () => {
    expect(isAllowed('/topic/tenant/7/alerts', { ...analyst, tenantId: null })).toBe(false)
  })
})
