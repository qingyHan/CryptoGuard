import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'

import { renderRoute } from '@test/render-route'

describe('NotFoundPage', () => {
  it('names the address that could not be found', async () => {
    await renderRoute({ history: ['/no-such-page'] })

    expect(screen.getByRole('heading', { level: 1, name: '这个页面不存在' })).toBeInTheDocument()
    expect(screen.getByText('/no-such-page')).toBeInTheDocument()
    await waitFor(() => {
      expect(document.title).toBe('页面不存在 · CryptoGuard')
    })
  })

  it('offers no way back when the page was opened directly', async () => {
    await renderRoute({ history: ['/no-such-page'] })

    expect(screen.queryByRole('button', { name: '返回上一页' })).not.toBeInTheDocument()
    expect(screen.getByText(/检查链接是否完整。/)).toBeInTheDocument()
  })

  it('returns to the previous address when one exists', async () => {
    await renderRoute({ history: ['/first-missing', '/second-missing'] })
    expect(screen.getByText('/second-missing')).toBeInTheDocument()

    await userEvent.click(screen.getByRole('button', { name: '返回上一页' }))

    expect(await screen.findByText('/first-missing')).toBeInTheDocument()
  })
})
