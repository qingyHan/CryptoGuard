import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import { ConfirmDialog, Dialog } from '@/shared/ui'

// A file of its own: the dialog implementation must not have been loaded by an earlier test.
describe('a dialog opening for the first time', () => {
  it('answers at once with what is opening while its implementation loads, then shows the dialog', async () => {
    const { rerender } = render(
      <Dialog open={false} onOpenChange={() => undefined} title="账户设置">
        <p>内容</p>
      </Dialog>,
    )
    expect(screen.queryByRole('status')).not.toBeInTheDocument()

    rerender(
      <Dialog open onOpenChange={() => undefined} title="账户设置">
        <p>内容</p>
      </Dialog>,
    )
    expect(screen.getByRole('status')).toHaveTextContent('正在打开账户设置…')

    expect(await screen.findByRole('dialog', { name: '账户设置' })).toBeInTheDocument()
    expect(screen.queryByText('正在打开账户设置…')).not.toBeInTheDocument()
  })

  it('does the same for a confirmation', async () => {
    render(
      <ConfirmDialog
        open
        onOpenChange={() => undefined}
        title="退出登录"
        description="退出后需要重新登录。"
        confirmLabel="退出"
        onConfirm={() => undefined}
      />,
    )
    expect(await screen.findByRole('alertdialog', { name: '退出登录' })).toBeInTheDocument()
  })
})
