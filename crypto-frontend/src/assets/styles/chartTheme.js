import { registerTheme } from 'echarts/core'

export const LIGHT_CHART_THEME = 'crypto-guard-light'
export const DARK_CHART_THEME = 'crypto-guard-dark'

const tokenNames = [
  'color-text-primary',
  'color-text-secondary',
  'color-text-tertiary',
  'color-text-inverse',
  'color-bg-card',
  'color-bg-elevated',
  'color-border-base',
  'color-border-light',
  'color-border-strong',
  'color-up',
  'color-down',
  'color-success-hover',
  'color-brand-500',
  'color-brand-300',
  'color-warning',
  'color-info',
  'color-cognition',
  'font-sans',
  'radius-md'
]

export const readChartTokens = (theme) => {
  if (typeof document === 'undefined') return {}
  const root = document.documentElement
  const previousTheme = root.dataset.theme
  const wasDark = root.classList.contains('dark')
  root.dataset.theme = theme
  root.classList.toggle('dark', theme === 'dark')
  const styles = getComputedStyle(root)
  const values = Object.fromEntries(
    tokenNames.map((name) => [name, styles.getPropertyValue(`--${name}`).trim()])
  )
  if (previousTheme) root.dataset.theme = previousTheme
  else delete root.dataset.theme
  root.classList.toggle('dark', wasDark)
  return values
}

const buildTheme = (tokens) => {
  const axis = tokens['color-text-tertiary']
  const border = tokens['color-border-base']
  const split = tokens['color-border-light']
  const text = tokens['color-text-secondary']

  return {
    color: [
      tokens['color-brand-500'],
      tokens['color-up'],
      tokens['color-down'],
      tokens['color-warning'],
      tokens['color-info'],
      tokens['color-cognition'],
      tokens['color-brand-300']
    ],
    backgroundColor: 'transparent',
    textStyle: {
      color: text,
      fontFamily: tokens['font-sans']
    },
    title: {
      textStyle: { color: tokens['color-text-primary'] },
      subtextStyle: { color: text }
    },
    legend: { textStyle: { color: text } },
    tooltip: {
      backgroundColor: tokens['color-bg-elevated'],
      borderColor: border,
      borderWidth: 1,
      textStyle: { color: tokens['color-text-primary'] }
    },
    categoryAxis: {
      axisLine: { lineStyle: { color: border } },
      axisTick: { lineStyle: { color: border } },
      axisLabel: { color: axis },
      splitLine: { lineStyle: { color: split } }
    },
    valueAxis: {
      axisLine: { lineStyle: { color: border } },
      axisTick: { lineStyle: { color: border } },
      axisLabel: { color: axis },
      splitLine: { lineStyle: { color: split } }
    },
    timeAxis: {
      axisLine: { lineStyle: { color: border } },
      axisLabel: { color: axis },
      splitLine: { lineStyle: { color: split } }
    },
    dataZoom: {
      textStyle: { color: text },
      borderColor: border,
      fillerColor: split,
      handleStyle: { color: tokens['color-brand-500'], borderColor: border }
    }
  }
}

let registered = false

export const registerChartThemes = () => {
  if (registered || typeof document === 'undefined' || !document.body) return
  registered = true
  registerTheme(LIGHT_CHART_THEME, buildTheme(readChartTokens('light')))
  registerTheme(DARK_CHART_THEME, buildTheme(readChartTokens('dark')))
}
