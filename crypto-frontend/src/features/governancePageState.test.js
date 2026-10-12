import { describe, expect, it } from 'vitest'
import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'

describe('governance workbench page state boundaries', () => {
  it('exposes arbitrage state at the PageShell boundary', async () => {
    const relativePath = 'arbitrage/ArbitrageWorkbenchWorkspace.vue'
    const stateName = 'arbitrageDataState'
    const source = await readFile(resolve(process.cwd(), 'src/features', relativePath), 'utf8')
    expect(source).toContain(`:data-state="${stateName}.state"`)
    expect(source).toContain(`:aria-busy="${stateName}.state === 'loading'"`)
  })

  it('exposes lineage state at the PageShell boundary', async () => {
    const relativePath = 'data-lineage/DataLineageWorkspace.vue'
    const stateName = 'lineageDataState'
    const source = await readFile(resolve(process.cwd(), 'src/features', relativePath), 'utf8')
    expect(source).toContain(`:data-state="${stateName}.state"`)
    expect(source).toContain(`:aria-busy="${stateName}.state === 'loading'"`)
  })

  it('exposes market state at the PageShell boundary', async () => {
    const source = await readFile(
      resolve(process.cwd(), 'src/features/market/MarketWorkspace.vue'),
      'utf8'
    )
    expect(source).toContain(':data-state="marketDataState.state"')
    expect(source).toContain(':aria-busy="marketDataState.state === \'loading\'"')
  })
})
