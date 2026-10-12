declare module '@/api/auth' {
  export function refreshToken(options?: { errorFeedback?: 'toast' | 'inline' }): Promise<unknown>
}
