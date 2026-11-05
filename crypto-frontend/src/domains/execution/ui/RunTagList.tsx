import { useQuery } from '@tanstack/react-query'

import { refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { KeyValueList } from '@/shared/ui'

import { executionQueries } from '../api/queries'

export interface RunTagListProps {
  platform: Platform
  runId: string
}

/** What a run was made from, as the backend tagged it; its absence or a failed read is said as such. */
export function RunTagList({ platform, runId }: RunTagListProps): React.JSX.Element {
  const tags = useQuery(executionQueries.runTags(platform, runId))
  return (
    <section aria-label="运行标签" className="flex flex-col gap-1.5">
      <h3 className="text-xs font-semibold text-text-2">运行标签</h3>
      {tags.isPending ? (
        <p className="text-xs text-text-3">正在读取运行标签…</p>
      ) : tags.isError ? (
        <p className="text-xs text-warning-fg">{`运行标签读取失败：${refusalText(tags.error)}`}</p>
      ) : tags.data.length === 0 ? (
        <p className="text-xs text-text-3">这次运行没有记录标签。</p>
      ) : (
        <KeyValueList items={tags.data.map((tag) => ({ key: tag.label, value: tag.value }))} />
      )}
    </section>
  )
}
