import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'

import '@/shared/styles/base.css'

import { App } from './App'

const container = document.getElementById('root')
if (container === null) {
  throw new Error('CryptoGuard: #root element is missing from index.html')
}

createRoot(container).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
