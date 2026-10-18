import { LockSimpleIcon } from '@phosphor-icons/react/dist/csr/LockSimple'

import { BrandMark } from '@/shared/ui'

import { LoginBackdrop, LoginInstrument } from './LoginInstrument'

const CAPABILITIES: readonly (readonly [string, string])[] = [
  ['多源融合', '十个数据源独立采集，每个融合价附带偏离与时效。'],
  ['证据研判', '从异常到证据，结论可以逐条核对。'],
  ['处置留痕', '接管、确认与释放全程记录，可复盘。'],
]

/** The wide-screen panel beside the sign-in form: what the product is, shown with its tolerance band. */
export function LoginShowcase(): React.JSX.Element {
  return (
    <aside
      aria-label="CryptoGuard 简介"
      className="relative isolate hidden flex-col justify-between gap-9 overflow-hidden border-r border-rule bg-ink-0 px-14 py-10 lg:flex"
    >
      <LoginBackdrop />
      <div className="flex items-center gap-3">
        <BrandMark size="lg" />
        <div className="flex flex-col">
          <span className="text-md font-semibold tracking-wide text-text-1">CryptoGuard</span>
          <span className="text-xs text-text-3">多源行情风控终端</span>
        </div>
      </div>
      <div className="flex max-w-2xl flex-col gap-8">
        <div className="flex flex-col gap-3.5">
          <p className="text-readout font-semibold tracking-tight text-balance text-text-1">
            每个读数，都带着它的<span className="text-brand">可信度</span>。
          </p>
          <p className="max-w-[52ch] text-md text-text-2">看清数据从哪里来、偏离多少、是否可信，再决定怎么处置。</p>
        </div>
        <LoginInstrument />
        <ul className="grid grid-cols-3 gap-5">
          {CAPABILITIES.map(([title, detail]) => (
            <li key={title} className="flex flex-col gap-1 border-t border-rule-strong/40 pt-3">
              <span className="text-sm font-semibold text-text-1">{title}</span>
              <span className="text-xs text-text-2">{detail}</span>
            </li>
          ))}
        </ul>
      </div>
      <p className="flex items-center gap-1.5 text-xs text-text-3">
        <LockSimpleIcon size={13} aria-hidden="true" />
        访问令牌只保存在内存中，刷新时经安全 Cookie 续期
      </p>
    </aside>
  )
}
