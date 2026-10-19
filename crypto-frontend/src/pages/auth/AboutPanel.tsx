const CAPABILITIES = [
  { mark: 'bg-consensus', title: '多源融合', text: '每个价格都附带偏离、时效与参与的数据源' },
  { mark: 'bg-accent', title: '证据研判', text: '从异常到结论，每一步都能回到证据核对' },
  { mark: 'bg-warning', title: '处置留痕', text: '接管、确认与释放全程记录，可以复盘' },
] as const

/** The product in one statement and its three capabilities. */
export function AboutPanel(): React.JSX.Element {
  return (
    <div className="rounded-overlay bg-ink-1 p-5 shadow-overlay">
      <p className="text-md font-bold text-text-1">每个读数，都带着它的可信度。</p>
      <p className="mt-2 text-sm leading-relaxed text-text-2">
        多个交易所独立采集、实时融合。谁偏离、偏多少、为什么被隔离，一眼看清，再决定怎么处置。
      </p>
      <ul className="mt-4 flex flex-col gap-3">
        {CAPABILITIES.map(({ mark, title, text }) => (
          <li key={title} className="flex items-start gap-3">
            <span aria-hidden="true" className={`mt-1 h-8 w-1 shrink-0 rounded-full ${mark}`} />
            <span>
              <span className="block text-sm font-semibold text-text-1">{title}</span>
              <span className="block text-xs text-text-3">{text}</span>
            </span>
          </li>
        ))}
      </ul>
    </div>
  )
}
