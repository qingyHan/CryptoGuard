import { describe, expect, it } from 'vitest'
import { readdirSync, readFileSync } from 'node:fs'
import { extname, resolve } from 'node:path'

const projectRoot = resolve(__dirname, '../..')
const read = (path) => readFileSync(resolve(projectRoot, path), 'utf8')
const styleBlock = (path) => read(path).match(/<style[^>]*>([\s\S]*?)<\/style>/)?.[1] || ''
const collectProductionSources = (directory) =>
  readdirSync(directory, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(directory, entry.name)
    if (entry.isDirectory()) return collectProductionSources(path)
    if (!['.js', '.vue'].includes(extname(entry.name)) || entry.name.endsWith('.test.js')) return []
    return [path]
  })
const collectStyleSources = (directory) =>
  readdirSync(directory, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(directory, entry.name)
    if (entry.isDirectory()) return collectStyleSources(path)
    return ['.vue', '.css', '.scss'].includes(extname(entry.name)) ? [path] : []
  })

const productionSources = collectProductionSources(resolve(projectRoot, 'src'))
const styleSources = collectStyleSources(resolve(projectRoot, 'src'))

const coreSurfaceFiles = [
  'src/features/layout/AppLayoutWorkspace.vue',
  'src/features/dashboard/components/DashboardAssetMetricCard.vue',
  'src/features/dashboard/components/DashboardOverviewStrip.vue',
  'src/features/dashboard/components/DataPipelineBar.vue',
  'src/features/dashboard/components/DataQualityPanel.vue',
  'src/components/layout/GlobalRealtimeBanner.vue',
  'src/features/analysis/components/ModelSignalDriftPanel.vue',
  'src/features/market/MarketWorkspace.vue',
  'src/features/market/components/MarketSourceCompareCard.vue',
  'src/features/market/components/MarketSummaryStrip.vue',
  'src/features/market/components/MarketKlineChart.vue',
  'src/features/market/components/MarketTickerGrid.vue',
  'src/features/analysis/AnalysisWorkspace.vue',
  'src/features/analysis/components/AnalysisMarketContextSection.vue',
  'src/features/analysis/components/AnalysisReportCard.vue',
  'src/features/analysis/components/TechnicalIndicatorsPanel.vue',
  'src/features/analysis/components/ModelOutcomePanel.vue',
  'src/features/analysis/components/MultiTimeframeConfluencePanel.vue',
  'src/features/analysis/components/RiskDecisionPanel.vue',
  'src/features/analysis/components/OnChainExchangeFlowPanel.vue',
  'src/features/analysis/components/SentimentDriversPanel.vue',
  'src/features/analysis/components/BacktestAttributionPanel.vue',
  'src/features/alerts/AlertsWorkspace.vue',
  'src/features/alerts/components/AlertsManagementCard.vue',
  'src/features/alerts/components/AlertsDetailDialog.vue',
  'src/features/alerts/components/AlertsStatsBar.vue',
  'src/features/alerts/components/AlertNotificationRoutingPanel.vue',
  'src/components/RealtimeStatusCard.vue',
  'src/features/copilot/CopilotWorkspace.vue',
  'src/features/copilot/components/CopilotLaunchButton.vue',
  'src/features/copilot/components/ChatPanel.vue',
  'src/features/copilot/components/ChatComposer.vue',
  'src/features/copilot/components/ChatLoadingBubble.vue',
  'src/features/copilot/components/ChatWelcomePanel.vue',
  'src/features/copilot/components/ChatSessionList.vue',
  'src/features/copilot/components/ChatStepTimeline.vue',
  'src/features/copilot/components/ChatMessageBubble.vue',
  'src/features/copilot/components/DynamicViewRenderer.vue',
  'src/features/copilot/components/EvidenceCard.vue',
  'src/features/copilot/components/WhyDrawer.vue',
  'src/features/arbitrage/ArbitrageWorkbenchWorkspace.vue',
  'src/features/strategies/StrategiesWorkspace.vue',
  'src/features/backtest/components/BacktestConfigPanel.vue',
  'src/features/backtest/components/BacktestResultPanel.vue',
  'src/features/backtest/components/BacktestRunHistoryPanel.vue',
  'src/features/paper-trading/PaperTradingWorkspace.vue',
  'src/features/symbol-management/SymbolManagementWorkspace.vue',
  'src/features/storage-governance/StorageGovernanceWorkspace.vue',
  'src/features/data-lineage/DataLineageWorkspace.vue',
  'src/components/layout/LinkHealthIndicator.vue',
  'src/views/Login.vue',
  'src/views/Register.vue',
  'src/views/NotFound.vue'
]

const marketChartSources = [
  'src/features/market/composables/useMarketWorkspace.js',
  'src/features/market/composables/useKlineOverlays.js',
  'src/features/market/composables/klineChartOption.js'
]

const analysisVisualSources = [
  'src/features/analysis/components/AnalysisMarketContextSection.vue',
  'src/features/analysis/components/TechnicalIndicatorsPanel.vue',
  'src/features/analysis/components/SentimentDriversPanel.vue',
  'src/features/dashboard/components/DataQualityPanel.vue'
]

const copilotChartSources = [
  'src/features/copilot/components/DynamicViewRenderer.vue',
  'src/features/copilot/components/EvidenceCard.vue',
  'src/features/copilot/components/dynamicViewKline.js',
  'src/features/copilot/components/dynamicViewOrderbook.js',
  'src/features/copilot/components/dynamicViewTradeBurst.js',
  'src/features/copilot/components/dynamicViewOnChainFlow.js',
  'src/features/copilot/components/dynamicViewCounterfactual.js'
]

const realtimeStatusSurfaceFiles = [
  'src/components/layout/LinkHealthIndicator.vue',
  'src/features/alerts/components/AlertsStatsBar.vue',
  'src/features/dq/DqQuarantineWorkbenchWorkspace.vue'
]

describe('design hygiene', () => {
  it('keeps every native table scroll region keyboard reachable', () => {
    for (const path of productionSources.filter((file) => file.endsWith('.vue'))) {
      const tables = readFileSync(path, 'utf8').match(/<el-table(?=[\s>])[^>]*>/g) || []
      for (const table of tables) {
        expect(table, path).toContain(':scrollbar-tabindex="0"')
      }
    }
  })
  it('does not attach click handlers or button roles to non-interactive HTML elements', () => {
    const nonInteractiveClickTarget = /<(?:div|span|li|tr)\b[^>]*(?:@click|role=["']button["'])/g

    for (const file of productionSources) {
      const source = readFileSync(file, 'utf8')
      expect(source.match(nonInteractiveClickTarget) || [], file).toEqual([])
    }
  })

  it('gives Element form controls an explicit accessible name', () => {
    const control = /<el-(?:select|switch|progress|input-number)\b[^>]*>/gs

    for (const file of productionSources.filter((path) => path.endsWith('.vue'))) {
      const source = readFileSync(file, 'utf8')
      for (const match of source.matchAll(control)) {
        expect(match[0], file).toMatch(/aria-(?:label|labelledby)=/)
      }
    }
  })

  it('keeps important declarations limited to the global reduced-motion override', () => {
    const importantDeclaration = /[\w-]+\s*:\s*[^;{}\n]*!important\s*;/g
    const declarations = styleSources.flatMap((file) =>
      [...readFileSync(file, 'utf8').matchAll(importantDeclaration)].map((match) => ({
        file,
        declaration: match[0]
      }))
    )

    expect(declarations).toHaveLength(4)
    expect(
      declarations.every(({ file }) =>
        file.replaceAll('\\', '/').endsWith('assets/styles/global.css')
      )
    ).toBe(true)
    expect(declarations.map(({ declaration }) => declaration)).toEqual(
      expect.arrayContaining([
        'scroll-behavior: auto !important;',
        'animation-iteration-count: 1 !important;'
      ])
    )
  })

  it('keeps responsive breakpoints and Element grid gutters on the governed scale', () => {
    const allowedBreakpoints = new Set(['640', '768', '1024', '1280'])
    const allowedGutters = new Set(['16', '24'])

    for (const file of productionSources) {
      const source = readFileSync(file, 'utf8')
      const breakpoints = source.matchAll(/@media[^\n{]*(?:min|max)-width\s*:\s*(\d+)px/g)
      const gutters = source.matchAll(/:gutter=["'](\d+)["']/g)

      for (const match of breakpoints) {
        expect(allowedBreakpoints.has(match[1]), `${file} uses ${match[1]}px`).toBe(true)
      }
      for (const match of gutters) {
        expect(allowedGutters.has(match[1]), `${file} uses gutter ${match[1]}`).toBe(true)
      }
    }
  })

  it('keeps production interfaces free of emoji-as-icon glyphs', () => {
    const emojiGlyph = /[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]/u

    for (const file of productionSources) {
      expect(readFileSync(file, 'utf8'), file).not.toMatch(emojiGlyph)
    }
  })

  it('routes animation and transition timing through design tokens', () => {
    const localTiming = /\b(?:\d+(?:\.\d+)?s|\d+ms)\b/

    for (const file of productionSources) {
      const source = readFileSync(file, 'utf8')
      const declarations =
        source.match(
          /(?:animation(?:-delay|-duration)?|transition(?:-delay|-duration)?)\s*:[^;\n]+/g
        ) || []

      for (const declaration of declarations) {
        expect(declaration, file).not.toMatch(localTiming)
      }
    }
  })

  it('keeps theme ownership in semantic tokens and the shared theme composable', () => {
    const tokens = read('src/assets/styles/tokens.css')
    const theme = read('src/composables/useTheme.js')
    const main = read('src/main.js')

    expect(tokens).toContain("[data-theme='dark']")
    expect(tokens).toContain('--color-bg-page')
    expect(tokens).toContain('--color-bg-card')
    expect(theme).toContain("document.documentElement.classList.toggle('dark'")
    expect(main).toContain("import 'element-plus/theme-chalk/dark/css-vars.css'")
  })

  it('self-hosts interface fonts without runtime Google Fonts requests', () => {
    const html = read('index.html')
    const main = read('src/main.js')

    expect(html).not.toContain('fonts.googleapis.com')
    expect(html).not.toContain('fonts.gstatic.com')
    expect(main).toContain('@fontsource-variable/ibm-plex-sans/wght.css')
    expect(main).toContain('@fontsource/ibm-plex-serif/latin-600.css')
    expect(main).toContain('@fontsource/ibm-plex-mono/latin-500.css')
  })

  it('keeps governed application surfaces free of local color literals', () => {
    for (const file of coreSurfaceFiles) {
      const styles = styleBlock(file)
      expect(styles, file).not.toMatch(/#[0-9a-f]{3,8}\b/i)
      expect(styles, file).not.toMatch(/rgba?\(\s*\d/i)
    }
  })

  it('keeps every production Vue and JavaScript source free of local color literals', () => {
    for (const file of productionSources) {
      const source = readFileSync(file, 'utf8')
      expect(source, file).not.toMatch(/#[0-9a-f]{3,8}\b/i)
      expect(source, file).not.toMatch(/rgba?\(\s*\d/i)
    }
  })

  it('keeps realtime channel semantics owned by the shared status component', () => {
    for (const file of realtimeStatusSurfaceFiles) {
      const source = read(file)
      expect(source, file).toContain('<RealtimeStatusCard')
      expect(source, file).toContain(
        "import RealtimeStatusCard from '@/components/RealtimeStatusCard.vue'"
      )
      expect(source, file).not.toMatch(/wsConnected\s*\?\s*['"]LIVE['"]\s*:\s*['"]OFFLINE['"]/)
    }

    const banner = read('src/components/layout/GlobalRealtimeBanner.vue')
    expect(banner).toContain("if (stateClass.value === 'offline') return 'OFFLINE'")
    expect(banner).toContain("return 'POLLING'")
  })

  it('keeps market chart options on the shared semantic palette', () => {
    for (const file of marketChartSources) {
      const source = read(file)
      expect(source, file).not.toMatch(/#[0-9a-f]{3,8}\b/i)
      expect(source, file).not.toMatch(/rgba?\(\s*\d/i)
    }

    const workspace = read('src/features/market/composables/useMarketWorkspace.js')
    const chartOption = read('src/features/market/composables/klineChartOption.js')
    expect(workspace).toContain('createKlineChartOption(currentChartColors())')
    expect(chartOption).toContain("color: chartColors['color-up']")
    expect(chartOption).toContain("color0: chartColors['color-down']")

    const funding = read('src/features/market/components/MarketFundingInsightCard.vue')
    expect(funding).toContain('readChartTokens(resolvedTheme.value)')
    expect(funding).toContain("chartColors.value['color-brand-500']")
    expect(funding).not.toContain("'var(--color-")
  })

  it('keeps analysis visual encodings on semantic tokens and shared chart themes', () => {
    for (const file of analysisVisualSources) {
      const source = read(file)
      expect(source, file).not.toMatch(/#[0-9a-f]{6}\b/i)
      expect(source, file).not.toMatch(/rgba?\(\s*\d/i)
    }

    const marketContext = read('src/features/analysis/components/AnalysisMarketContextSection.vue')
    const dqPanel = read('src/features/dashboard/components/DataQualityPanel.vue')
    expect(marketContext).not.toContain('itemStyle: { color:')
    expect(marketContext).toContain('data: series.map((item) => item.name)')
    expect(dqPanel).not.toContain('areaStyle:')
  })

  it('keeps copilot charts theme-reactive and free of local color literals', () => {
    for (const file of copilotChartSources) {
      const source = read(file)
      expect(source, file).not.toMatch(/#[0-9a-f]{6}\b/i)
      expect(source, file).not.toMatch(/rgba?\(\s*\d/i)
    }

    const renderer = read('src/features/copilot/components/DynamicViewRenderer.vue')
    const evidence = read('src/features/copilot/components/EvidenceCard.vue')
    expect(renderer).toContain('readChartTokens(resolvedTheme.value)')
    expect(evidence).toContain('buildKlineOption(parsedPayload.value, chartColors.value)')
    expect(evidence).toContain('buildDepthOption(parsedPayload.value, chartColors.value)')
  })

  it('keeps execution workbench charts on the active semantic palette', () => {
    const resultPanel = read('src/features/backtest/components/BacktestResultPanel.vue')

    expect(resultPanel).not.toMatch(/#[0-9a-f]{6}\b/i)
    expect(resultPanel).not.toMatch(/rgba?\(\s*\d/i)
    expect(resultPanel).toContain('readChartTokens(resolvedTheme.value)')
    expect(resultPanel).toContain('resolvedTheme.value], throttledRender')
  })

  it('keeps the dashboard price chart theme-reactive without a local gradient', () => {
    const dashboard = read('src/features/dashboard/composables/useDashboardWorkspace.js')

    expect(dashboard).toContain('readChartTokens(resolvedTheme.value)')
    expect(dashboard).toContain("color: dashboardChartColors.value['color-brand-500']")
    expect(dashboard).not.toContain('areaStyle:')
  })

  it('keeps P1 information semantics centralized', () => {
    const globalStyles = read('src/assets/styles/global.css')
    const signalDrift = read('src/features/analysis/components/ModelSignalDriftPanel.vue')
    const modelOutcome = read('src/features/analysis/components/ModelOutcomePanel.vue')
    const evidence = read('src/features/copilot/components/EvidenceCard.vue')
    const alertDetail = read('src/features/alerts/components/AlertsDetailDialog.vue')

    expect(globalStyles).toContain('font-variant-numeric: tabular-nums')
    expect(signalDrift.match(/<el-card\b/g)).toHaveLength(1)
    expect(modelOutcome).toContain('<ProvenanceBadge :value="metricProvenance" />')
    expect(evidence).toContain('<ProvenanceBadge :value="provenance" />')
    expect(alertDetail).toContain('<ProvenanceBadge :value="ref.provenance" />')
  })

  it('keeps market state motion directional and reduced-motion safe', () => {
    const ticker = read('src/features/market/components/MarketTickerGrid.vue')
    const market = read('src/features/market/MarketWorkspace.vue')

    expect(ticker).toContain('animation: priceFlashUp var(--duration-feedback) var(--ease-out)')
    expect(ticker).toContain('animation: priceFlashDown var(--duration-feedback) var(--ease-out)')
    expect(ticker).toMatch(/prefers-reduced-motion[\s\S]+\.market-card\.price-flash/)
    expect(market).toContain("'is-realtime-degraded': !wsConnected")
    expect(market).toContain('filter: saturate(0.62)')
  })

  it('limits count-up motion to dashboard KPIs and respects reduced motion', () => {
    const animatedNumber = read('src/features/dashboard/components/AnimatedNumber.vue')
    const assetMetric = read('src/features/dashboard/components/DashboardAssetMetricCard.vue')
    const overview = read('src/features/dashboard/components/DashboardOverviewStrip.vue')

    expect(animatedNumber).toContain("window.matchMedia?.('(prefers-reduced-motion: reduce)')")
    expect(animatedNumber).toContain('cancelAnimationFrame(animationFrame)')
    expect(animatedNumber).toContain('default: 250')
    expect(assetMetric).toContain('<AnimatedNumber :value="price"')
    expect(overview.match(/<AnimatedNumber\b/g)).toHaveLength(4)
  })

  it('keeps Copilot viewport ownership and remaining drawers explicit', () => {
    const tokens = read('src/assets/styles/tokens.css')
    const globalStyles = read('src/assets/styles/global.css')
    const whyDrawer = read('src/features/copilot/components/WhyDrawer.vue')
    const chatPanel = read('src/features/copilot/components/ChatPanel.vue')
    const copilotWorkspace = read('src/features/copilot/CopilotWorkspace.vue')
    const pageShell = read('src/components/layout/PageShell.vue')
    const placeholder = read('src/components/LoadErrorPlaceholder.vue')
    const dashboard = read('src/features/dashboard/DashboardWorkspace.vue')
    const analysis = read('src/features/analysis/AnalysisWorkspace.vue')

    expect(tokens).toContain('--duration-drawer: 240ms')
    expect(globalStyles).toContain('.copilot-drawer-overlay')
    expect(whyDrawer).toContain('modal-class="copilot-drawer-overlay"')
    expect(whyDrawer).toContain('append-to-body')
    expect(chatPanel).toContain('class="copilot-conversation"')
    expect(chatPanel).not.toContain('<el-drawer')
    expect(copilotWorkspace).toContain('class="copilot-page-shell"')
    expect(copilotWorkspace).toContain('height: 100%')
    expect(copilotWorkspace).toContain('min-height: 0')
    expect(pageShell).not.toMatch(/animation:\s*page-shell-in[^;]*\bboth\b/)
    expect(placeholder).toContain("['rows', 'chart'].includes(value)")
    expect(dashboard).toContain('skeleton-variant="chart"')
    expect(analysis).toContain('skeleton-variant="chart"')
  })

  it('keeps the alert-to-evidence-to-chat journey explicitly wired', () => {
    const alerts = read('src/features/alerts/AlertsWorkspace.vue')
    const management = read('src/features/alerts/components/AlertsManagementCard.vue')
    const whyDrawer = read('src/features/copilot/components/WhyDrawer.vue')
    const chatPanel = read('src/features/copilot/components/ChatPanel.vue')
    const router = read('src/router/index.js')

    expect(management).toContain('智能追因')
    expect(alerts).toContain('@focus-market-event="handleWhyDrilldown"')
    expect(alerts).toContain('@continue-chat="handleContinueFromWhy"')
    expect(whyDrawer).toContain("emit('continue-chat'")
    expect(whyDrawer).not.toContain("new CustomEvent('focus-market-event'")
    expect(alerts).toContain("name: 'Copilot'")
    expect(alerts).not.toContain('<ChatPanel')
    expect(chatPanel).toContain('alertId: normalizedContext.value.alertId || null')
    expect(router).toContain("path: 'copilot'")
  })

  it('keeps command hierarchy and workbench failure semantics explicit', () => {
    const dashboard = read('src/features/dashboard/DashboardWorkspace.vue')
    const dashboardLogic = read('src/features/dashboard/composables/useDashboardWorkspace.js')
    const alerts = read('src/features/alerts/components/AlertsManagementCard.vue')
    const strategies = read('src/features/strategies/StrategiesWorkspace.vue')
    const symbols = read('src/features/symbol-management/SymbolManagementWorkspace.vue')
    const arbitrage = read('src/features/arbitrage/ArbitrageWorkbenchWorkspace.vue')
    const backtest = read('src/features/backtest/BacktestWorkspace.vue')
    const dq = read('src/features/dq/DqQuarantineWorkbenchWorkspace.vue')
    const layout = read('src/features/layout/AppLayoutWorkspace.vue')

    expect(dashboard.indexOf('SYSTEM HEALTH')).toBeLessThan(dashboard.indexOf('MARKET INCIDENTS'))
    expect(dashboard.indexOf('MARKET INCIDENTS')).toBeLessThan(dashboard.indexOf('WATCHLIST'))
    expect(dashboardLogic).toContain('部分数据暂不可用：')
    expect(dashboardLogic).toContain('仪表盘数据源均不可用')
    expect(alerts).toContain('<LoadErrorPlaceholder')
    for (const source of [strategies, symbols, arbitrage, dq]) {
      expect(source).toContain('class="workspace-load-error" role="alert"')
      expect(source).toContain('empty-text')
    }
    expect(backtest).toContain('strategyLoadWarning')
    expect(layout).toContain('<GlobalRealtimeBanner />')
  })

  it('keeps governance charts theme-reactive and free of local palettes', () => {
    const storage = read('src/features/storage-governance/StorageGovernanceWorkspace.vue')
    const lineage = read('src/features/data-lineage/DataLineageWorkspace.vue')

    for (const [file, source] of [
      ['src/features/storage-governance/StorageGovernanceWorkspace.vue', storage],
      ['src/features/data-lineage/DataLineageWorkspace.vue', lineage]
    ]) {
      expect(source, file).not.toMatch(/#[0-9a-f]{6}\b/i)
      expect(source, file).not.toMatch(/rgba?\(\s*\d/i)
      expect(source, file).toContain('readChartTokens(resolvedTheme.value)')
    }
  })

  it('does not reintroduce decorative gradients or hover lifts in core surfaces', () => {
    for (const file of coreSurfaceFiles) {
      const styles = styleBlock(file)
      expect(styles, file).not.toMatch(/(?:linear|radial)-gradient\(/)
      expect(styles, file).not.toMatch(/:hover[\s\S]{0,160}translateY\(/)
    }
  })

  it('registers one light and one dark chart theme from CSS tokens', () => {
    const chartTheme = read('src/assets/styles/chartTheme.js')

    expect(chartTheme).toContain("LIGHT_CHART_THEME = 'crypto-guard-light'")
    expect(chartTheme).toContain("DARK_CHART_THEME = 'crypto-guard-dark'")
    expect(chartTheme).toContain('styles.getPropertyValue(`--${name}`)')
    expect(chartTheme.match(/registerTheme\(/g)).toHaveLength(2)
  })

  it('keeps direct ECharts instances on the active shared theme', () => {
    const source = read('src/features/analysis/components/ModelSignalDriftPanel.vue')
    const initializers = source.match(/echarts\.init\([^\n]+/g) || []

    expect(initializers).toHaveLength(2)
    expect(initializers.every((call) => call.includes('chartThemeName.value'))).toBe(true)
    expect(source).toContain('watch(chartThemeName')
  })
})
