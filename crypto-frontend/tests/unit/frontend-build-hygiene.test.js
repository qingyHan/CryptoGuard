import { describe, expect, it } from 'vitest'
import { readdirSync, readFileSync, statSync } from 'node:fs'
import { resolve } from 'node:path'

const projectRoot = resolve(__dirname, '../..')
const sourceExtensions = new Set(['.js', '.vue'])

function collectSourceFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = resolve(dir, entry.name)
    if (entry.isDirectory()) return collectSourceFiles(path)
    return [...sourceExtensions].some((ext) => entry.name.endsWith(ext)) ? [path] : []
  })
}

describe('frontend build hygiene', () => {
  it('serves the favicon referenced by index.html', () => {
    const html = readFileSync(resolve(projectRoot, 'index.html'), 'utf8')
    const faviconHref = html.match(/<link\s+rel="icon"\s+href="([^"]+)"/)?.[1]
    expect(faviconHref).toMatch(/^\/favicon\.(ico|svg)$/)

    const favicon = statSync(resolve(projectRoot, `public${faviconHref}`))
    expect(favicon.isFile()).toBe(true)
    expect(favicon.size).toBeGreaterThan(0)
  })

  it('keeps Element Plus on-demand instead of globally bundling it', () => {
    const main = readFileSync(resolve(projectRoot, 'src/main.js'), 'utf8')

    expect(main).not.toMatch(/import\s+ElementPlus\s+from\s+['"]element-plus['"]/)
    expect(main).not.toContain("import 'element-plus/dist/index.css'")
    expect(main).not.toContain('app.use(ElementPlus)')
    expect(main).not.toContain('Object.entries(ElementPlusIconsVue)')
  })

  it('keeps real chunk warnings while suppressing noisy plugin timing warnings', () => {
    const viteConfig = readFileSync(resolve(projectRoot, 'vite.config.js'), 'utf8')

    expect(viteConfig).toContain('chunkSizeWarningLimit: 800')
    expect(viteConfig).toMatch(/checks:\s*{\s*pluginTimings:\s*false\s*}/s)
  })

  it('does not keep unused lodash-es as a direct dependency', () => {
    const manifest = JSON.parse(readFileSync(resolve(projectRoot, 'package.json'), 'utf8'))

    expect(manifest.dependencies).not.toHaveProperty('lodash-es')
  })

  it('routes high-frequency infrastructure logs through devLog utilities', () => {
    const highFrequencyFiles = [
      'src/api/cognition.js',
      'src/api/market.js',
      'src/api/monitor.js',
      'src/composables/useWebSocket.js',
      'src/composables/useAnalysisWorkbench.js',
      'src/composables/useSymbols.js',
      'src/features/dashboard/composables/useDashboardWorkspace.js',
      'src/features/market/composables/useMarketWorkspace.js',
      'src/utils/request.js',
      'src/utils/websocket.js'
    ]

    for (const file of highFrequencyFiles) {
      const source = readFileSync(resolve(projectRoot, file), 'utf8')
      expect(source, file).not.toContain('console.')
    }
  })

  it('routes Agent chat entry logs through devLog utilities', () => {
    const source = readFileSync(
      resolve(projectRoot, 'src/features/copilot/components/ChatPanel.vue'),
      'utf8'
    )

    expect(source).not.toContain('console.')
  })

  it('routes DQ quarantine workbench logs through devLog utilities', () => {
    const source = readFileSync(
      resolve(projectRoot, 'src/features/dq/DqQuarantineWorkbenchWorkspace.vue'),
      'utf8'
    )

    expect(source).not.toContain('console.')
  })

  it('routes alerts workbench logs through devLog utilities', () => {
    const source = readFileSync(resolve(projectRoot, 'src/features/alerts/AlertsWorkspace.vue'), 'utf8')

    expect(source).not.toContain('console.')
  })

  it('routes arbitrage workbench logs through devLog utilities', () => {
    const source = readFileSync(
      resolve(projectRoot, 'src/features/arbitrage/ArbitrageWorkbenchWorkspace.vue'),
      'utf8'
    )

    expect(source).not.toContain('console.')
  })

  it('routes shared symbol selector logs through devLog utilities', () => {
    const source = readFileSync(resolve(projectRoot, 'src/components/SymbolSelector.vue'), 'utf8')

    expect(source).not.toContain('console.')
  })

  it('routes backtest workspace logs through devLog utilities', () => {
    const files = [
      'src/features/backtest/BacktestWorkspace.vue',
      'src/components/BacktestRunHistoryPanel.vue'
    ]

    for (const file of files) {
      const source = readFileSync(resolve(projectRoot, file), 'utf8')
      expect(source, file).not.toContain('console.')
    }
  })

  it('routes layout shell logs through devLog utilities', () => {
    const source = readFileSync(
      resolve(projectRoot, 'src/features/layout/AppLayoutWorkspace.vue'),
      'utf8'
    )

    expect(source).not.toContain('console.')
  })

  it('routes strategies workspace logs through devLog utilities', () => {
    const source = readFileSync(
      resolve(projectRoot, 'src/features/strategies/StrategiesWorkspace.vue'),
      'utf8'
    )

    expect(source).not.toContain('console.')
  })

  it('routes symbol management workspace logs through devLog utilities', () => {
    const source = readFileSync(
      resolve(projectRoot, 'src/features/symbol-management/SymbolManagementWorkspace.vue'),
      'utf8'
    )

    expect(source).not.toContain('console.')
  })

  it('does not leave direct console calls in frontend source', () => {
    const files = collectSourceFiles(resolve(projectRoot, 'src'))

    for (const file of files) {
      const source = readFileSync(file, 'utf8')
      expect(source, file).not.toMatch(/console\.(log|warn|error|info|debug)/)
    }
  })
})
