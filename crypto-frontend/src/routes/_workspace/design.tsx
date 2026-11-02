import { createFileRoute } from '@tanstack/react-router'

import { DesignPage } from '@/pages/design'

export const Route = createFileRoute('/_workspace/design')({
  staticData: { title: '设计走查' },
  component: DesignPage,
})
