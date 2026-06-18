import { describe, expect, it } from 'vitest'
import { readFileSync, statSync } from 'node:fs'
import { resolve } from 'node:path'

const projectRoot = resolve(__dirname, '../..')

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
      'src/api/market.js',
      'src/composables/useWebSocket.js',
      'src/features/market/composables/useMarketWorkspace.js',
      'src/utils/request.js',
      'src/utils/websocket.js'
    ]

    for (const file of highFrequencyFiles) {
      const source = readFileSync(resolve(projectRoot, file), 'utf8')
      expect(source, file).not.toContain('console.')
    }
  })
})
