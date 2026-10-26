import { describe, expect, it } from 'vitest'

import { sample } from '@test/fixtures/samples'

import { aiConfigurationOf, systemConsolesOf } from '@/domains/admin/api/dto'

type Entry = Record<string, unknown>
type Body = Entry & { providers: Entry[] }

const isEntry = (value: unknown): value is Entry => typeof value === 'object' && value !== null && !Array.isArray(value)
const entriesOf = (value: unknown): Entry[] => (Array.isArray(value) ? value.filter(isEntry) : [])

function aiBody(): Body {
  const body = sample('admin/ai.ready').body
  if (!isEntry(body)) throw new Error('the AI sample is not an object')
  return { ...body, providers: entriesOf(body['providers']) }
}

const directory = (): unknown[] => entriesOf(sample('admin/consoles.ok').body)

/** The directory with the console at `index` replaced by `change` of it. */
const withEntry = (index: number, change: (entry: Entry) => unknown) => (): unknown[] => {
  const entries = directory()
  const entry = entries[index]
  entries[index] = change(isEntry(entry) ? entry : {})
  return entries
}

describe('aiConfigurationOf', () => {
  it('keeps only the listed fields, dropping anything else such as a key [A-T7-10]', () => {
    const body = { ...aiBody(), apiKey: 'sk-secret', extra: 1 }

    expect(aiConfigurationOf(body)).toEqual({
      forcedOff: false,
      canAttemptLlm: true,
      timeoutSeconds: 30,
      maxRetries: 2,
      providers: [
        { slot: 'primary', hasEndpoint: true, hasModel: true, hasKey: true, configured: true },
        { slot: 'secondary', hasEndpoint: true, hasModel: true, hasKey: false, configured: false },
      ],
    })
  })

  it('keeps a forced-off configuration [A-T7-10]', () => {
    expect(aiConfigurationOf(sample('admin/ai.forced-off').body)).toMatchObject({
      forcedOff: true,
      canAttemptLlm: false,
    })
  })

  it.each<[string, (body: Body) => unknown]>([
    ['a body that is not an object', () => 'text'],
    ['another configuration source', (body) => ({ ...body, configurationSource: 'DATABASE' })],
    ['a tested connectivity', (body) => ({ ...body, connectivity: 'OK' })],
    ['a validated evidence check', (body) => ({ ...body, evidenceValidation: 'PASSED' })],
    ['a non-boolean switch', (body) => ({ ...body, forcedOff: 'no' })],
    ['a timeout out of range', (body) => ({ ...body, timeoutSeconds: 0 })],
    ['a fractional retry count', (body) => ({ ...body, maxRetries: 1.5 })],
    ['a retry count out of range', (body) => ({ ...body, maxRetries: 11 })],
    ['one provider', (body) => ({ ...body, providers: body.providers.slice(0, 1) })],
    ['providers out of order', (body) => ({ ...body, providers: body.providers.toReversed() })],
    ['a provider that is not an object', (body) => ({ ...body, providers: [null, body.providers[1]] })],
    [
      'a configured flag that disagrees with its parts',
      (body) => ({ ...body, providers: [{ ...body.providers[0], configured: false }, body.providers[1]] }),
    ],
    ['an attempt flag that disagrees with the providers', (body) => ({ ...body, canAttemptLlm: false })],
    ['an attempt flag while forced off', (body) => ({ ...body, forcedOff: true })],
  ])('rejects %s [A-T7-11]', (_label, change) => {
    expect(() => aiConfigurationOf(change(aiBody()))).toThrow(TypeError)
  })
})

describe('systemConsolesOf', () => {
  it('reads the three consoles in order, with their links and whether they were probed [A-T7-15]', () => {
    expect(systemConsolesOf(directory())).toEqual([
      {
        id: 'flink',
        name: 'Flink Web UI',
        status: 'RUNNING',
        probed: true,
        checkedAt: 1_760_753_100_000,
        link: { state: 'configured', url: 'https://flink.example.com/' },
      },
      {
        id: 'grafana',
        name: 'Grafana',
        status: 'UNKNOWN',
        probed: false,
        checkedAt: undefined,
        link: { state: 'not-configured' },
      },
      {
        id: 'prometheus',
        name: 'Prometheus',
        status: 'UNKNOWN',
        probed: false,
        checkedAt: undefined,
        link: { state: 'invalid' },
      },
    ])
  })

  it('accepts a check time from a clock running ahead of this one', () => {
    const ahead = withEntry(0, (entry) => ({ ...entry, checkedAt: Date.now() + 3_600_000 }))
    expect(systemConsolesOf(ahead())[0]?.probed).toBe(true)
  })

  it.each<[string, () => unknown]>([
    ['a body that is not a list', () => ({})],
    ['two consoles', () => directory().slice(0, 2)],
    ['consoles out of order', () => directory().toReversed()],
    ['a console that is not an object', withEntry(1, () => 'grafana')],
    ['an empty name', withEntry(0, (entry) => ({ ...entry, name: ' ' }))],
    ['other access roles', withEntry(0, (entry) => ({ ...entry, accessRoles: ['ROLE_ADMIN'] }))],
    ['an unknown status', withEntry(0, (entry) => ({ ...entry, status: 'GREEN' }))],
    ['Flink without its check scope', withEntry(0, (entry) => ({ ...entry, checkScope: 'NOT_CHECKED' }))],
    ['Flink without a check time', withEntry(0, (entry) => ({ ...entry, checkedAt: null }))],
    ['a check time that is not positive', withEntry(0, (entry) => ({ ...entry, checkedAt: 0 }))],
    ['a made-up health for an unprobed console', withEntry(1, (entry) => ({ ...entry, status: 'RUNNING' }))],
    ['a check time for an unprobed console', withEntry(2, (entry) => ({ ...entry, checkedAt: 1 }))],
    ['an unknown link state', withEntry(0, (entry) => ({ ...entry, linkState: 'MAYBE' }))],
    ['a configured link without an address', withEntry(0, (entry) => ({ ...entry, consoleUrl: null }))],
    ['an address that is not a URL', withEntry(0, (entry) => ({ ...entry, consoleUrl: 'not a url' }))],
    ['an address that is not http', withEntry(0, (entry) => ({ ...entry, consoleUrl: 'javascript:alert(1)' }))],
    [
      'an address with credentials',
      withEntry(0, (entry) => ({ ...entry, consoleUrl: 'https://u:p@flink.example.com/' })),
    ],
    ['an address with a query', withEntry(0, (entry) => ({ ...entry, consoleUrl: 'https://flink.example.com/?a=1' }))],
    ['an address with a fragment', withEntry(0, (entry) => ({ ...entry, consoleUrl: 'https://flink.example.com/#x' }))],
    [
      'an address for a link that is not configured',
      withEntry(1, (entry) => ({ ...entry, consoleUrl: 'https://g.example.com/' })),
    ],
    ['an address for an invalid link', withEntry(2, (entry) => ({ ...entry, consoleUrl: 'https://p.example.com/' }))],
  ])('rejects %s [A-T7-13] [A-T7-14]', (_label, make) => {
    expect(() => systemConsolesOf(make())).toThrow(TypeError)
  })
})
