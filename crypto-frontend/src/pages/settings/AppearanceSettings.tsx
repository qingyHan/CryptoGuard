import { CircleHalfIcon } from '@phosphor-icons/react/dist/csr/CircleHalf'
import { MoonStarsIcon } from '@phosphor-icons/react/dist/csr/MoonStars'
import { SunIcon } from '@phosphor-icons/react/dist/csr/Sun'

import {
  useAppearance,
  useAppearanceController,
  type Density,
  type Direction,
  type ThemePreference,
} from '@/shared/lib/appearance'
import { OptionGroup } from '@/shared/ui'

const DIRECTIONS: readonly { value: Direction; label: string; description: string }[] = [
  { value: 'green-up', label: '绿涨红跌', description: '国际通行的约定' },
  { value: 'red-up', label: '红涨绿跌', description: '国内行情软件的习惯' },
  { value: 'blue-orange', label: '蓝涨橙跌', description: '色觉差异时更易区分' },
]

const DENSITIES: readonly { value: Density; label: string; description: string }[] = [
  { value: 'comfortable', label: '舒适', description: '表格行高 36 像素' },
  { value: 'compact', label: '紧凑', description: '表格行高 28 像素，一屏看到更多行' },
]

/** Theme, colour convention and row density, applied at once to every open tab. */
export function AppearanceSettings(): React.JSX.Element {
  const controller = useAppearanceController()
  const { appearance, theme, persisted } = useAppearance(controller)
  const themes = [
    {
      value: 'system',
      label: '跟随系统',
      description: `当前为${theme === 'dark' ? '深色' : '浅色'}`,
      icon: <CircleHalfIcon size={28} weight="duotone" />,
    },
    { value: 'light', label: '浅色', description: '宣纸底，墨色字', icon: <SunIcon size={28} weight="duotone" /> },
    {
      value: 'dark',
      label: '深色',
      description: '暖调墨黑，宜于夜间',
      icon: <MoonStarsIcon size={28} weight="duotone" />,
    },
  ] satisfies readonly { value: ThemePreference; label: string; description: string; icon: React.JSX.Element }[]

  return (
    <div className="flex flex-col gap-6 rounded-panel bg-ink-1 p-5 shadow-panel">
      <OptionGroup
        legend="主题"
        name="theme"
        value={appearance.theme}
        options={themes}
        onChange={(next) => {
          controller.set({ ...appearance, theme: next })
        }}
      />
      <OptionGroup
        legend="涨跌颜色"
        name="direction"
        value={appearance.direction}
        options={DIRECTIONS}
        onChange={(next) => {
          controller.set({ ...appearance, direction: next })
        }}
        footer={
          <p className="flex items-center gap-4 text-sm text-text-2">
            示例
            <span className="text-up-fg tabular">▲ +1.24%</span>
            <span className="text-down-fg tabular">▼ −0.86%</span>
          </p>
        }
      />
      <OptionGroup
        legend="密度"
        name="density"
        value={appearance.density}
        options={DENSITIES}
        onChange={(next) => {
          controller.set({ ...appearance, density: next })
        }}
      />
      <div className="flex flex-col gap-1 border-t border-rule pt-4 text-xs text-text-3">
        <p>只影响这台浏览器；已打开的其他标签页会立即同步。</p>
        {!persisted && <output className="text-warning-fg">浏览器无法保存偏好，当前主题仅在本次会话生效。</output>}
      </div>
    </div>
  )
}
