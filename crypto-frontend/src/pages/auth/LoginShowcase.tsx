import { BrandMark } from '@/shared/ui'

import { GraphPaper, LoginInstrument } from './LoginInstrument'

const CAPABILITIES: readonly (readonly [string, string])[] = [
  ['多源融合与容差校验', '每个融合价都附带各源偏离与时效。'],
  ['预警与智能研判', '从异常到证据，结论可以核对。'],
  ['处置留痕', '接管、确认与释放全程可复盘。'],
]

/** The wide-screen panel beside the sign-in form: what the product is, shown with its tolerance band. */
export function LoginShowcase(): React.JSX.Element {
  return (
    <aside
      aria-label="CryptoGuard 简介"
      className="relative isolate hidden flex-col justify-between gap-10 overflow-hidden border-r border-rule bg-ink-0 px-12 py-10 lg:flex xl:px-16"
    >
      <GraphPaper />
      <div className="flex items-center gap-3">
        <BrandMark />
        <span className="text-md font-semibold text-text-1">CryptoGuard</span>
      </div>
      <div className="flex max-w-xl flex-col gap-8">
        <div className="flex flex-col gap-3">
          <p className="text-xl font-semibold text-text-1">每个读数，都带着它的可信度。</p>
          <p className="text-text-2">
            多源加密行情的风控与研判终端：看清数据从哪里来、偏离多少、是否可信，再决定怎么处置。
          </p>
        </div>
        <LoginInstrument />
        <ol className="grid gap-4 xl:grid-cols-3">
          {CAPABILITIES.map(([title, detail], index) => (
            <li key={title} className="flex flex-col gap-1 border-t border-rule pt-3">
              <span className="text-xs text-text-3 tabular">0{index + 1}</span>
              <span className="text-sm font-medium text-text-1">{title}</span>
              <span className="text-xs text-text-2">{detail}</span>
            </li>
          ))}
        </ol>
      </div>
      <p className="text-xs text-text-3">访问令牌只保存在内存中，刷新时经安全 Cookie 续期。</p>
    </aside>
  )
}
