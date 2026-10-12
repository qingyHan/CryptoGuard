import 'axios'

declare module 'axios' {
  interface AxiosRequestConfig {
    /** inline 由调用页面展示失败和恢复；不改变请求拒绝或鉴权语义。 */
    errorFeedback?: 'toast' | 'inline'
  }
}
