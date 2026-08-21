/**
 * 为受保护页安装浏览器级实时链路替身。
 *
 * Vite 会把 SockJS/STOMP 依赖作为独立模块请求加载；只 mock `/api/**` 不足以保证 E2E
 * 真正脱离后端。此处理器后注册并通过 `fallback()` 把非实时请求交还给各 spec 的领域 mock。
 */
export const installBackendFreeBrowserMocks = async (page) => {
  await page.route('**/*', async (route) => {
    const requestUrl = route.request().url()

    if (/sockjs-client/i.test(requestUrl)) {
      await route.fulfill({
        status: 200,
        contentType: 'application/javascript',
        body: `
          export default class SockJS {
            constructor(url) {
              this.url = url
              this.readyState = 1
            }
            close() {
              this.readyState = 3
            }
          }
        `
      })
      return
    }

    if (/stompjs/i.test(requestUrl)) {
      await route.fulfill({
        status: 200,
        contentType: 'application/javascript',
        body: `
          export class Client {
            constructor(options = {}) {
              this.options = options
              this.subscriptions = new Map()
            }
            activate() {
              Promise.resolve().then(() => this.options.onConnect?.({}))
            }
            deactivate() {
              this.options.onDisconnect?.()
            }
            subscribe(destination, callback) {
              const subscription = {
                destination,
                unsubscribe: () => this.subscriptions.delete(destination)
              }
              this.subscriptions.set(destination, { callback, subscription })
              return subscription
            }
          }
        `
      })
      return
    }

    const url = new URL(requestUrl)
    if (url.pathname.startsWith('/ws/info')) {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          websocket: false,
          origins: ['*:*'],
          cookie_needed: false,
          entropy: 1
        })
      })
      return
    }

    await route.fallback()
  })
}
