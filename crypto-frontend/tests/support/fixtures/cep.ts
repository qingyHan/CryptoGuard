/** CEP IR v2：同一时点的累计涨幅与放量，供接口和页面测试共读。 */
export const COMPILED_CEP_RULE = JSON.stringify({
  schemaVersion: 2,
  ruleName: '五分钟上涨且放量',
  symbol: 'BTC-USDT',
  interval: '1m',
  steps: [
    {
      patternName: 'trigger',
      conditions: [
        { conditionType: 'PRICE_SPIKE', operator: 'GREATER_THAN', value: '1', observationWindowMinutes: 5 },
        { conditionType: 'VOLUME_ANOMALY', operator: 'GREATER_THAN_OR_EQUAL', value: '2', observationWindowMinutes: 5 },
      ],
    },
  ],
})

/** 根据新增事件契约构造的组合命中样本，不是实际项目栈抓取。 */
export const CEP_MATCH_ALERT = {
  id: 15,
  alertId: 'cep-five-minute-match',
  alertType: 'CEP_RULE_MATCH',
  symbol: 'BTC-USDT',
  severity: 'HIGH',
  triggerTime: '2026-11-14T10:05:00Z',
  currentPrice: 102,
  lifecycleStatus: 'OPEN',
  isRead: false,
  sourceExchange: 'composite',
  message: '五分钟上涨且放量规则命中',
  metadata: {
    schemaVersion: 2,
    ruleId: 'cep-five-minute',
    ruleVersion: 'ir2.1',
    ruleName: '五分钟上涨且放量',
    matchedConditions: [
      {
        stepIndex: 0,
        patternName: 'trigger',
        matchedAtMs: 1_794_650_700_000,
        conditionType: 'PRICE_SPIKE',
        operator: 'GREATER_THAN',
        threshold: '1',
        observationWindowMinutes: 5,
        numerator: '200',
        denominator: '100',
        startTimeMs: 1_794_650_400_000,
        endTimeMs: 1_794_650_700_000,
      },
      {
        stepIndex: 0,
        patternName: 'trigger',
        matchedAtMs: 1_794_650_700_000,
        conditionType: 'VOLUME_ANOMALY',
        operator: 'GREATER_THAN_OR_EQUAL',
        threshold: '2',
        observationWindowMinutes: 5,
        numerator: '2000',
        denominator: '1000',
        startTimeMs: 1_794_650_100_000,
        endTimeMs: 1_794_650_700_000,
      },
    ],
  },
} as const
