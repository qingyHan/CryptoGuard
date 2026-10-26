import { QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query'
import { act, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'

import { ApiError, type ApiErrorKind } from '@/shared/lib/errors'
import { ReadPanel } from '@/shared/ui'

const failure = (kind: ApiErrorKind): ApiError => new ApiError({ kind, endpoint: 'GET /risk/decision', message: 'raw' })

/**
 * Renders a ReadPanel over one query answered by `backend.answer`, which the test switches; the
 * query's own retries come at once and get the same answer, so they do not change the outcome.
 */
function renderPanel(backend: { answer: () => Promise<string> }) {
  const client = new QueryClient({ defaultOptions: { queries: { retryDelay: 0 } } })
  function Probe(): React.JSX.Element {
    const read = useQuery({ queryKey: ['probe'], queryFn: () => backend.answer() })
    return (
      <ReadPanel id="risk" title="风控" read={read} subject="风控决策">
        {(data) => <p>决策：{data}</p>}
      </ReadPanel>
    )
  }
  render(
    <QueryClientProvider client={client}>
      <Probe />
    </QueryClientProvider>,
  )
  return { client, panel: () => screen.getByRole('region', { name: '风控' }) }
}

describe('ReadPanel, what replaced the load-error placeholder', () => {
  it('says only that the account may not read it: no content and no retry [A-W7-42→M69]', async () => {
    const { panel } = renderPanel({ answer: () => Promise.reject(failure('forbidden')) })

    expect(await within(panel()).findByText('当前账号无权查看风控决策。')).toBeInTheDocument()
    expect(within(panel()).queryByText(/^决策：/)).not.toBeInTheDocument()
    expect(within(panel()).queryByRole('button')).not.toBeInTheDocument()
  })

  it('offers a retry when the first read fails, and shows the content once it succeeds [A-W7-42→M69]', async () => {
    const backend = { answer: (): Promise<string> => Promise.reject(failure('server')) }
    const { panel } = renderPanel(backend)

    const alert = await within(panel()).findByRole('alert')
    expect(alert).toHaveTextContent('风控决策读取失败')
    backend.answer = () => Promise.resolve('放行')
    await userEvent.click(within(alert).getByRole('button', { name: '重试' }))

    expect(await within(panel()).findByText('决策：放行')).toBeInTheDocument()
    expect(within(panel()).queryByRole('alert')).not.toBeInTheDocument()
  })

  it('keeps the content through a failed refresh and says it is from before [A-W7-42→M69]', async () => {
    const backend = { answer: (): Promise<string> => Promise.resolve('放行') }
    const { client, panel } = renderPanel(backend)
    expect(await within(panel()).findByText('决策：放行')).toBeInTheDocument()
    backend.answer = () => Promise.reject(failure('network'))

    await act(async () => {
      await client.refetchQueries({ queryKey: ['probe'] })
    })

    expect(await within(panel()).findByText(/最近一次刷新失败，显示的是/)).toBeInTheDocument()
    expect(within(panel()).getByText('决策：放行')).toBeInTheDocument()
    expect(within(panel()).getByText(/已延迟/)).toBeInTheDocument()
  })
})
