import { useEffect, useState } from 'react'

/** The current time (epoch ms), moving on every second, for "3 秒前" readings. */
export function useNow(): number {
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    const timer = setInterval(() => {
      setNow(Date.now())
    }, 1_000)
    return () => {
      clearInterval(timer)
    }
  }, [])
  return now
}
