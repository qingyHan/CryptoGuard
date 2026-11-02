import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'

import { reportFrontendError, reportUncaughtErrors } from '@/shared/lib/telemetry'
import '@/shared/styles/base.css'

import { App } from './App'

const container = document.getElementById('root')
if (container === null) {
  throw new Error('CryptoGuard: #root element is missing from index.html')
}

reportUncaughtErrors()

createRoot(container, {
  // Render errors a boundary caught are reported by that boundary; these are the ones none caught.
  onUncaughtError: (error, info) => {
    reportFrontendError('react', error, { componentStack: info.componentStack })
  },
}).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
