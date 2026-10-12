import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import DataLineage from '@/features/data-lineage/DataLineageWorkspace.vue'
import request from '@/utils/request'
import { getLineageLinks, getLineageNodes } from './dataLineage'

const originalAdapter = request.defaults.adapter
afterEach(() => {
  request.defaults.adapter = originalAdapter
})

function respond(data, code = 200) {
  request.defaults.adapter = async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: JSON.stringify({ code, message: 'success', data })
  })
}

describe('lineage API response boundary', () => {
  it.each(['nodes', 'links'])(
    'renders malformed %s as failure through transport → API → workspace',
    async (invalidEndpoint) => {
      request.defaults.adapter = async (config) => ({
        config,
        status: 200,
        statusText: 'OK',
        headers: {},
        data: JSON.stringify({
          code: 200,
          data: config.url?.endsWith(invalidEndpoint)
            ? null
            : config.url?.endsWith('nodes')
              ? [{ name: 'source' }]
              : []
        })
      })
      const wrapper = shallowMount(DataLineage, {
        global: {
          stubs: {
            PageShell: { template: '<main><slot /></main>' },
            'el-card': { template: '<div><slot /></div>' }
          },
          directives: { loading: () => {} }
        }
      })
      try {
        await flushPromises()
        expect(wrapper.vm.lineageDataState).toMatchObject({
          state: invalidEndpoint === 'nodes' ? 'error' : 'degraded',
          retryable: true,
          errorCode: `lineage_${invalidEndpoint}_unavailable`
        })
        expect(wrapper.vm.nodes).toHaveLength(invalidEndpoint === 'nodes' ? 0 : 1)
      } finally {
        wrapper.unmount()
      }
    }
  )

  it.each([null, false, 0, '', {}, [null], [[]], [true]])(
    'rejects malformed payload instead of reporting an empty graph: %j',
    async (data) => {
      respond(data)
      await expect(getLineageNodes()).rejects.toThrow('格式无效')
      await expect(getLineageLinks()).rejects.toThrow('格式无效')
    }
  )

  it.each([204, 401, 403])(
    'rejects controlled business code %s even with an array',
    async (code) => {
      respond([], code)
      await expect(getLineageNodes()).rejects.toMatchObject({ status: code })
      await expect(getLineageLinks()).rejects.toMatchObject({ status: code })
    }
  )

  it('accepts legitimate empty lists', async () => {
    respond([])
    await expect(getLineageNodes()).resolves.toEqual([])
    await expect(getLineageLinks()).resolves.toEqual([])
  })

  it('rejects missing identities and incomplete edge endpoints', async () => {
    respond([{ status: 'RUNNING' }])
    await expect(getLineageNodes()).rejects.toThrow('有效标识')
    respond([{ source: 'source', target: '' }])
    await expect(getLineageLinks()).rejects.toThrow('有效端点')
  })

  it('unwraps nodes and links at the API boundary', async () => {
    const nodes = [{ id: 'source', name: '交易所' }]
    const links = [{ source: 'source', target: 'stream' }]
    respond(nodes)
    expect(await getLineageNodes()).toEqual(nodes)
    respond(links)
    expect(await getLineageLinks()).toEqual(links)
  })
})
