/**
 * Hands `body` to the browser to deliver to `url` as JSON, even while the page unloads; nothing waits
 * for an answer. False when the browser would not queue it.
 */
export function sendBeacon(url: string, body: unknown): boolean {
  return navigator.sendBeacon(url, new Blob([JSON.stringify(body)], { type: 'application/json' }))
}
