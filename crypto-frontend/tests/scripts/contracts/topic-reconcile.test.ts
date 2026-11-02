import { describe, expect, it } from 'vitest'

import { readBackendAcl, reconcileTopics } from '../../../scripts/contracts/topic-reconcile.ts'

// Shaped like the backend's WebSocketConfig.isDestinationAllowed and WebSocketPushService.
const CONFIG = `
  if (dest.startsWith("/user/")) { return user != null && dest.equals("/user/queue/notifications"); }
  if (dest.startsWith("/topic/")) {
    return topicMatches(dest, "/topic/alerts")
        || topicMatches(dest, "/topic/price")
        || topicMatches(dest, "/topic/system");
  }
  return topicMatches("/topic/" + suffix, "/topic/alerts")
      || topicMatches("/topic/" + suffix, "/topic/arbitrage");
`
const PUSH = `
  messagingTemplate.convertAndSend(alertDestination(alertRecord, null), view);
  private String alertDestination(AlertRecord a, String s) { return alertScopeDestination(t, u, "alerts"); }
  String destination = "/topic/price/" + symbol;
  messagingTemplate.convertAndSend("/topic/system", message);
  messagingTemplate.convertAndSendToUser(username, "/queue/notifications", message);
`
const TABLE = {
  topicBases: ['/topic/alerts', '/topic/price', '/topic/system'],
  publicTopics: ['/topic/system', '/topic/alerts', '/topic/price'],
  scopedSuffixes: ['arbitrage', 'alerts'],
}

describe('readBackendAcl', () => {
  it('reads the public topics and the scoped suffixes the backend allows', () => {
    expect(readBackendAcl(CONFIG)).toEqual({
      public: ['/topic/alerts', '/topic/price', '/topic/system'],
      scoped: ['alerts', 'arbitrage'],
    })
  })
})

describe('reconcileTopics', () => {
  it('passes when every subscribed topic is pushed and allowed, and the rule copies match', () => {
    expect(reconcileTopics(TABLE, PUSH, CONFIG)).toEqual([])
  })

  it('reports a topic the backend never sends to', () => {
    expect(reconcileTopics({ ...TABLE, topicBases: [...TABLE.topicBases, '/topic/heartbeat'] }, PUSH, CONFIG)).toEqual([
      "/topic/heartbeat: the backend's WebSocketPushService never sends to it",
      "/topic/heartbeat: the backend's subscription rule does not allow it",
    ])
  })

  it('reports a backend rule that drifted from the frontend copy', () => {
    const narrower = CONFIG.replace('|| topicMatches(dest, "/topic/system")', '').replace(
      '|| topicMatches("/topic/" + suffix, "/topic/arbitrage")',
      '',
    )
    expect(reconcileTopics(TABLE, PUSH, narrower)).toEqual([
      "/topic/system: the backend's subscription rule does not allow it",
      'public topics differ: frontend allows /topic/alerts, /topic/price, /topic/system; backend allows /topic/alerts, /topic/price',
      'scoped suffixes differ: frontend allows alerts, arbitrage; backend allows alerts',
    ])
  })

  it('reports a backend that no longer reads as expected, and a lost notification queue', () => {
    expect(reconcileTopics({ ...TABLE, topicBases: [] }, '', '')).toEqual([
      'WebSocketConfig: no topicMatches(dest, "/topic/…") rule could be read',
      'public topics differ: frontend allows /topic/alerts, /topic/price, /topic/system; backend allows ',
      'scoped suffixes differ: frontend allows alerts, arbitrage; backend allows ',
      '/user/queue/notifications: the backend no longer sends user notifications to /queue/notifications',
      '/user/queue/notifications: the backend no longer allows subscribing to it',
    ])
  })
})
