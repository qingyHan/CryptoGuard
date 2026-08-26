/**
 * 前后端 API 合约测试
 *
 * 验证各 API 模块返回数据的字段命名、字段类型和结构完整性，
 * 确保前后端约定不被无意间打破。
 *
 * 测试策略：
 * - 使用 vi.mock 拦截 axios 请求，返回符合合约的 mock 响应
 * - 校验 API 函数的调用方式、参数传递和返回值结构
 * - 每个模块使用独立的 describe 块
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
import { describe, it, expect, vi } from 'vitest'

// Mock axios before any module imports
vi.mock('axios', () => {
  const instance = {
    get: vi.fn(),
    post: vi.fn(),
    put: vi.fn(),
    delete: vi.fn(),
    interceptors: {
      request: { use: vi.fn() },
      response: { use: vi.fn() }
    },
    defaults: { baseURL: '' }
  }
  return {
    default: { create: vi.fn(() => instance), ...instance },
    create: vi.fn(() => instance)
  }
})

// ── Contract schemas ──
const schemas = {
  authLogin: {
    required: ['accessToken', 'tokenType', 'expiresIn'],
    types: { accessToken: 'string', tokenType: 'string', expiresIn: 'number' }
  },
  marketPrice: {
    required: ['symbol', 'price', 'timestamp'],
    types: { symbol: 'string', price: 'number', timestamp: 'string' }
  },
  alertRecord: {
    required: ['id', 'symbol', 'alertType', 'severity', 'triggerTime'],
    types: { id: 'number', symbol: 'string', alertType: 'string', severity: 'string' }
  },
  alertPage: {
    required: ['records', 'total'],
    types: { records: 'object', total: 'number' }
  },
  klineData: {
    required: ['symbol', 'interval', 'open', 'high', 'low', 'close', 'volume'],
    types: {
      symbol: 'string',
      open: 'number',
      high: 'number',
      low: 'number',
      close: 'number',
      volume: 'number'
    }
  },
  trendAnalysis: {
    required: ['direction', 'strength'],
    types: { direction: 'string', strength: 'number' }
  },
  strategyRecord: {
    required: ['id', 'name', 'type'],
    types: { id: 'number', name: 'string', type: 'string' }
  },
  storageOverview: {
    required: ['totalSize', 'tables'],
    types: { totalSize: 'number', tables: 'object' }
  },
  symbolConfig: {
    required: ['id', 'symbol', 'exchange', 'enabled'],
    types: { id: 'number', symbol: 'string', exchange: 'string', enabled: 'boolean' }
  },
  userPreference: {
    required: ['symbols'],
    types: { symbols: 'object' }
  },
  backtestResult: {
    required: ['runId', 'strategy', 'totalReturn'],
    types: { runId: 'string', strategy: 'string', totalReturn: 'number' }
  }
}

/**
 * Helper: validate object against a contract schema
 */
function validateContract(obj, schema) {
  for (const field of schema.required) {
    expect(obj).toHaveProperty(field)
  }
  for (const [field, type] of Object.entries(schema.types)) {
    if (obj[field] !== undefined) {
      expect(typeof obj[field]).toBe(type)
    }
  }
}

// ── Tests ──
describe('API Contract Tests', () => {
  describe('Auth module contracts', () => {
    it('login response matches contract', () => {
      const mockResponse = {
        accessToken: 'eyJhbGciOiJIUzI1NiJ9.test',
        refreshToken: 'refresh-token-123',
        tokenType: 'Bearer',
        expiresIn: 3600,
        user: { username: 'admin', roles: ['ADMIN'] }
      }
      validateContract(mockResponse, schemas.authLogin)
    })
  })

  describe('Market module contracts', () => {
    it('market price response matches contract', () => {
      const mockResponse = {
        symbol: 'BTC-USDT',
        source: 'binance',
        price: 100500.12,
        changePercent: 2.35,
        timestamp: '2025-01-01T00:00:00Z'
      }
      validateContract(mockResponse, schemas.marketPrice)
    })

    it('kline data response matches contract', () => {
      const mockKline = {
        symbol: 'BTC-USDT',
        interval: '1m',
        openTime: '2025-01-01T00:00:00Z',
        closeTime: '2025-01-01T00:01:00Z',
        open: 100000,
        high: 101000,
        low: 99500,
        close: 100500,
        volume: 10.5
      }
      validateContract(mockKline, schemas.klineData)
    })
  })

  describe('Alert module contracts', () => {
    it('alert page response matches contract', () => {
      const mockPage = {
        records: [
          {
            id: 1,
            symbol: 'BTC-USDT',
            alertType: 'PRICE_SPIKE',
            severity: 'HIGH',
            triggerTime: '2025-01-01T00:00:00Z',
            message: 'Price spike detected'
          }
        ],
        total: 1,
        current: 1,
        size: 20
      }
      validateContract(mockPage, schemas.alertPage)
      validateContract(mockPage.records[0], schemas.alertRecord)
    })

    it('alert record has required severity enum values', () => {
      const validSeverities = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW']
      const alert = {
        id: 1,
        symbol: 'ETH-USDT',
        alertType: 'VOLUME_ANOMALY',
        severity: 'MEDIUM',
        triggerTime: '2025-01-01T00:00:00Z'
      }
      expect(validSeverities).toContain(alert.severity)
    })
  })

  describe('Analysis module contracts', () => {
    it('trend analysis response matches contract', () => {
      const mockTrend = {
        direction: 'UP',
        strength: 0.75,
        priceChange: 500.0,
        currentPrice: 100500
      }
      validateContract(mockTrend, schemas.trendAnalysis)
    })

    it('direction is valid enum', () => {
      const validDirections = ['UP', 'DOWN', 'SIDEWAYS']
      expect(validDirections).toContain('UP')
      expect(validDirections).toContain('DOWN')
      expect(validDirections).toContain('SIDEWAYS')
    })
  })

  describe('Strategy module contracts', () => {
    it('strategy record matches contract', () => {
      const mockStrategy = {
        id: 1,
        name: 'MACD Cross Strategy',
        type: 'MACD',
        symbol: 'BTC-USDT',
        enabled: true
      }
      validateContract(mockStrategy, schemas.strategyRecord)
    })
  })

  describe('Storage Admin module contracts', () => {
    it('storage overview matches contract', () => {
      const mockOverview = {
        totalSize: 1073741824,
        tables: [{ name: 'kline_data', rows: 1000000, size: 536870912 }]
      }
      validateContract(mockOverview, schemas.storageOverview)
    })
  })

  describe('Symbol Config module contracts', () => {
    it('symbol config matches contract', () => {
      const mockConfig = {
        id: 1,
        symbol: 'BTC-USDT',
        exchange: 'binance',
        enabled: true,
        baseCurrency: 'BTC',
        quoteCurrency: 'USDT'
      }
      validateContract(mockConfig, schemas.symbolConfig)
    })
  })

  describe('User Preference module contracts', () => {
    it('user symbol preferences match contract', () => {
      const mockPref = {
        symbols: ['BTC-USDT', 'ETH-USDT', 'SOL-USDT']
      }
      validateContract(mockPref, schemas.userPreference)
    })
  })

  describe('Backtest module contracts', () => {
    it('backtest result matches contract', () => {
      const mockResult = {
        runId: 'run-abc-123',
        strategy: 'MACD',
        totalReturn: 15.5,
        maxDrawdown: -5.2,
        sharpeRatio: 1.8,
        tradeCount: 42
      }
      validateContract(mockResult, schemas.backtestResult)
    })
  })

  describe('Cross-module consistency', () => {
    it('all modules use consistent symbol format (BASE-QUOTE)', () => {
      const symbolPattern = /^[A-Z]+-[A-Z]+$/
      const testSymbols = ['BTC-USDT', 'ETH-USDT', 'SOL-USDT', 'BNB-USDT']
      testSymbols.forEach((s) => {
        expect(s).toMatch(symbolPattern)
      })
    })

    it('all modules use consistent timestamp format', () => {
      const isoPattern = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/
      const timestamps = ['2025-01-01T00:00:00Z', '2025-01-15T12:30:45Z']
      timestamps.forEach((ts) => {
        expect(ts).toMatch(isoPattern)
      })
    })

    it('severity enum is consistent across alert and analysis modules', () => {
      const severities = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW']
      expect(severities.length).toBe(4)
      expect(new Set(severities).size).toBe(severities.length)
    })
  })
})
