import { useState } from 'react'

import { TIMELINE_KIND_TEXT, type TimelineEntry, type TimelineKind } from '@/domains/dq'
import { SegmentedControl } from '@/shared/ui'

import { timeText } from './format'

type Filter = TimelineKind | 'all'

const FILTERS: readonly { value: Filter; label: string }[] = [
  { value: 'all', label: '全部' },
  { value: 'lifecycle', label: TIMELINE_KIND_TEXT.lifecycle },
  { value: 'remediation', label: TIMELINE_KIND_TEXT.remediation },
  { value: 'manual', label: TIMELINE_KIND_TEXT.manual },
  { value: 'acknowledgement', label: TIMELINE_KIND_TEXT.acknowledgement },
]

/** The four audit trails as one, newest first, with a choice of one kind. */
export function Timeline({ entries }: { entries: readonly TimelineEntry[] }): React.JSX.Element {
  const [filter, setFilter] = useState<Filter>('all')
  const shown = filter === 'all' ? entries : entries.filter((entry) => entry.kind === filter)
  return (
    <div className="flex flex-col gap-4">
      <SegmentedControl
        label="记录类型"
        name="dq-timeline-kind"
        value={filter}
        options={FILTERS}
        onChange={setFilter}
      />
      {shown.length === 0 ? (
        <p className="py-6 text-sm text-text-3">
          {filter === 'all' ? '最近暂无处置与确认记录。' : `最近暂无${TIMELINE_KIND_TEXT[filter]}记录。`}
        </p>
      ) : (
        <ol aria-label="处置时间线" className="flex flex-col">
          {shown.map((entry) => (
            <li
              key={entry.key}
              className="grid grid-cols-[7.5rem_minmax(0,1fr)] gap-4 border-b border-rule py-3 last:border-b-0"
            >
              <div className="flex flex-col gap-1">
                <time className="text-xs text-text-3 tabular">{timeText(entry.at)}</time>
                <span className="text-xs text-text-2">{TIMELINE_KIND_TEXT[entry.kind]}</span>
              </div>
              <div className="flex min-w-0 flex-col gap-0.5">
                <p className="text-sm font-semibold text-text-1">{entry.title}</p>
                {entry.lines.map((line) => (
                  <p key={line} className="text-sm text-text-2">
                    {line}
                  </p>
                ))}
              </div>
            </li>
          ))}
        </ol>
      )}
    </div>
  )
}
