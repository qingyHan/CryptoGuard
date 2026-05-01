import { computed } from 'vue'
import { shallowMount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ModelOutcomePanel from './ModelOutcomePanel.vue'

const makeComponent = (name) => ({
  name,
  template: '<section><slot name="header" /><slot /></section>'
})

const tableStub = {
  props: ['data'],
  setup(props) {
    const serialized = computed(() => JSON.stringify(props.data || []))
    return { serialized }
  },
  template: '<section><slot /><span>{{ serialized }}</span></section>'
}

describe('ModelOutcomePanel', () => {
  it('should render physical model registry readiness and audit evidence', () => {
    const wrapper = shallowMount(ModelOutcomePanel, {
      props: {
        summary: { hitRate: 61.5, horizonMinutes: 15, pathType: 'ACTIVE' },
        items: [],
        scorecards: [],
        activeScorecards: [],
        recommendation: { status: 'KEEP_BASELINE', recommendedModel: 'stat-v1' },
        governance: {
          decision: {
            status: 'ROLLBACK_TO_CHAMPION',
            action: 'KEEP_OR_RESTORE_CHAMPION'
          }
        },
        gate: { gateStatus: 'BASELINE_LOCKED', selectedModel: 'stat-v1' },
        physicalRegistry: {
          physicalRegistryEnabled: true,
          ready: true,
          status: 'PASS',
          entries: [
            {
              role: 'baseline',
              modelName: 'stat-v1',
              modelVersion: 'stat-v1.physical-v2',
              featureVersion: 'technical-1m-v2'
            }
          ],
          audits: [
            {
              changeType: 'BOOTSTRAPPED',
              modelName: 'stat-v1'
            }
          ],
          reasons: []
        }
      },
      global: {
        stubs: {
          'el-card': makeComponent('ElCard'),
          'el-tag': makeComponent('ElTag'),
          'el-table': tableStub,
          'el-table-column': true,
          'el-empty': true
        }
      }
    })

    expect(wrapper.text()).toContain('Registry PASS')
    expect(wrapper.text()).toContain('1 个模型条目 / 1 条审计')
    expect(wrapper.text()).toContain('stat-v1.physical-v2')
    expect(wrapper.text()).toContain('BOOTSTRAPPED')
    expect(wrapper.text()).toContain('ROLLBACK_TO_CHAMPION')
  })
})
