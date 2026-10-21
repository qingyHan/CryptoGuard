/**
 * A real investigation turn as the cognition sidecar streamed it (`POST /cognition/chat/stream`), captured
 * on the local compose stack on 2026-10-21 with no language model configured: 42 events over about 11
 * seconds, three rounds of tool calls, the template answer, then `final`, `completed` and `done`. Shared
 * by the component tests and the end-to-end tests, which replay it.
 */

/** The session id the capture was made under; replays swap in the session the client generated. */
const CAPTURED_SESSION = 'session-74cb20858d01aeee'

export interface CapturedEvent {
  event: string
  payload: Record<string, unknown>
}

export const CAPTURED_TURN: readonly CapturedEvent[] = [
  {
    event: 'accepted',
    payload: {
      sessionId: 'session-74cb20858d01aeee',
      requestId: 'req-873454cc78feec5a',
      mode: 'agent',
    },
  },
  {
    event: 'stage',
    payload: {
      name: 'initialize',
    },
  },
  {
    event: 'session',
    payload: {
      sessionId: 'session-74cb20858d01aeee',
      correlationId: 'agent-session-74cb20858d01aeee-fc1cc765',
      symbol: 'BTC-USDT',
    },
  },
  {
    event: 'step',
    payload: {
      stepIndex: 0,
      status: 'reasoning',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_kline',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_kline',
      status: 'completed',
    },
  },
  {
    event: 'evidence',
    payload: {
      stepIndex: 0,
      tool: 'query_kline',
      provenance: 'DERIVED',
      source: 'canonical-kline',
      retrievedAt: '2026-10-21T03:48:43.753059+00:00',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_alerts',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_alerts',
      status: 'completed',
    },
  },
  {
    event: 'evidence',
    payload: {
      stepIndex: 0,
      tool: 'query_alerts',
      provenance: 'DERIVED',
      source: 'mysql/alert_record',
      retrievedAt: '2026-10-21T03:48:43.798570+00:00',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_funding_rate',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_funding_rate',
      status: 'completed',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_orderbook_snapshot',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_orderbook_snapshot',
      status: 'failed',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_arbitrage_events',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 0,
      tool: 'query_arbitrage_events',
      status: 'completed',
    },
  },
  {
    event: 'step',
    payload: {
      stepIndex: 1,
      status: 'reasoning',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'query_kline',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'query_kline',
      status: 'completed',
    },
  },
  {
    event: 'evidence',
    payload: {
      stepIndex: 1,
      tool: 'query_kline',
      provenance: 'DERIVED',
      source: 'canonical-kline',
      retrievedAt: '2026-10-21T03:48:46.733635+00:00',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'query_alerts',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'query_alerts',
      status: 'completed',
    },
  },
  {
    event: 'evidence',
    payload: {
      stepIndex: 1,
      tool: 'query_alerts',
      provenance: 'DERIVED',
      source: 'mysql/alert_record',
      retrievedAt: '2026-10-21T03:48:46.756446+00:00',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'get_feature_snapshot',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'get_feature_snapshot',
      status: 'completed',
    },
  },
  {
    event: 'evidence',
    payload: {
      stepIndex: 1,
      tool: 'get_feature_snapshot',
      provenance: 'DERIVED',
      source: 'clickhouse/ads_feature_snapshot_1m',
      retrievedAt: '2026-10-21T03:48:46.798152+00:00',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'get_model_prediction',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'get_model_prediction',
      status: 'completed',
    },
  },
  {
    event: 'evidence',
    payload: {
      stepIndex: 1,
      tool: 'get_model_prediction',
      provenance: 'DERIVED',
      source: 'ads_model_signal_active_1m',
      retrievedAt: '2026-10-21T03:48:46.825361+00:00',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'fetch_onchain_near',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 1,
      tool: 'fetch_onchain_near',
      status: 'completed',
    },
  },
  {
    event: 'step',
    payload: {
      stepIndex: 2,
      status: 'reasoning',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 2,
      tool: 'query_alerts',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 2,
      tool: 'query_alerts',
      status: 'completed',
    },
  },
  {
    event: 'evidence',
    payload: {
      stepIndex: 2,
      tool: 'query_alerts',
      provenance: 'DERIVED',
      source: 'mysql/alert_record',
      retrievedAt: '2026-10-21T03:48:50.415015+00:00',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 2,
      tool: 'query_alerts',
      status: 'started',
    },
  },
  {
    event: 'tool_status',
    payload: {
      stepIndex: 2,
      tool: 'query_alerts',
      status: 'completed',
    },
  },
  {
    event: 'evidence',
    payload: {
      stepIndex: 2,
      tool: 'query_alerts',
      provenance: 'DERIVED',
      source: 'mysql/alert_record',
      retrievedAt: '2026-10-21T03:48:50.431308+00:00',
    },
  },
  {
    event: 'delta',
    payload: {
      text: 'LLM 推理当前降级（原因：tool_call_budget_exhausted），但我已基于项目内数据工具完成一轮证据拉取。\n\n交易对：BTC-USDT\n证据概览：K线 5 条；告警 3 条；query_funding_rate 失败: unqualified_project_evidence；query_orderbook_snapshot 失败: JavaApiError: tool_execution_failed；query_arbitrage_events 证据未通过: empty；K线 3 条；告警 3 条；get_feature_snapshot 可用事实（DERIVED，来源：clickhouse/ads_feature_snapshot_1m）；get_model_prediction 可用事实（DERIVED，来源：ads_model_signal_active_1m）；fetch_onchain_near 证据未通过: empty；告警 2 条；告警 1 条\n\n基于已观测数据的回答：当前可以先把问题拆成行情、告警、套利三个证据面继续判断；若某一项 count 为 0，表示项目内对应链路没有返回可用样本，而不是市场一定没有事件。原始问题：请先查询项目内证据，概述 BTC-USDT 当前行情与预警\n工具链：fetch_onchain_near(ok); query_alerts(ok); query_alerts(ok)',
    },
  },
  {
    event: 'final',
    payload: {
      sessionId: 'session-74cb20858d01aeee',
      mode: 'agent',
      steps: [
        {
          stepIndex: 0,
          thought: null,
          actionName: 'query_kline',
          isFinal: false,
          latencyMs: 3935,
        },
        {
          stepIndex: 0,
          thought: null,
          actionName: 'query_alerts',
          isFinal: false,
          latencyMs: 3935,
        },
        {
          stepIndex: 0,
          thought: null,
          actionName: 'query_funding_rate',
          isFinal: false,
          latencyMs: 3935,
        },
        {
          stepIndex: 0,
          thought: null,
          actionName: 'query_orderbook_snapshot',
          isFinal: false,
          latencyMs: 3935,
        },
        {
          stepIndex: 0,
          thought: null,
          actionName: 'query_arbitrage_events',
          isFinal: false,
          latencyMs: 3935,
        },
        {
          stepIndex: 1,
          thought: null,
          actionName: 'query_kline',
          isFinal: false,
          latencyMs: 2781,
        },
        {
          stepIndex: 1,
          thought: null,
          actionName: 'query_alerts',
          isFinal: false,
          latencyMs: 2781,
        },
        {
          stepIndex: 1,
          thought: null,
          actionName: 'get_feature_snapshot',
          isFinal: false,
          latencyMs: 2781,
        },
        {
          stepIndex: 1,
          thought: null,
          actionName: 'get_model_prediction',
          isFinal: false,
          latencyMs: 2781,
        },
        {
          stepIndex: 1,
          thought: null,
          actionName: 'fetch_onchain_near',
          isFinal: false,
          latencyMs: 2781,
        },
        {
          stepIndex: 2,
          thought: null,
          actionName: 'query_alerts',
          isFinal: false,
          latencyMs: 3519,
        },
        {
          stepIndex: 2,
          thought: null,
          actionName: 'query_alerts',
          isFinal: false,
          latencyMs: 3519,
        },
      ],
      tokensIn: 10411,
      tokensOut: 2198,
      totalTokens: 12609,
      totalLatencyMs: 10938,
      correlationId: 'agent-session-74cb20858d01aeee-fc1cc765',
      isTemplateFallback: true,
      fallbackReason: 'tool_call_budget_exhausted',
      grounded: true,
      evidenceCount: 8,
      dataMissingReason: null,
      truncated: true,
      viewSpec: {
        type: 'KLINE_TREND',
        title: 'BTC-USDT · 15m K线走势（推理证据）',
        data: {
          klines: [
            {
              symbol: 'BTC-USDT',
              interval: '15m',
              open_time: '2026-10-21T03:30:00',
              close_time: '2026-10-21T03:44:59',
              open: 82789.17,
              high: 82870.4,
              low: 82747.3,
              close: 82758.1,
              volume: 139.79974406,
              quote_volume: 11577130.84912387,
              trades: 16146,
              insert_time: '2026-10-21T03:44:59',
            },
            {
              symbol: 'BTC-USDT',
              interval: '15m',
              open_time: '2026-10-21T03:15:00',
              close_time: '2026-10-21T03:29:59',
              open: 82786.73,
              high: 82801.5,
              low: 82734.7,
              close: 82789.16,
              volume: 86.93258179,
              quote_volume: 7195088.17602567,
              trades: 13489,
              insert_time: '2026-10-21T03:29:59',
            },
            {
              symbol: 'BTC-USDT',
              interval: '15m',
              open_time: '2026-10-21T03:00:00',
              close_time: '2026-10-21T03:14:59',
              open: 82773.56,
              high: 82788.4,
              low: 82735.0,
              close: 82786.73,
              volume: 45.51615338,
              quote_volume: 3766550.82070656,
              trades: 5953,
              insert_time: '2026-10-21T03:14:59',
            },
          ],
          interval: '15m',
        },
      },
    },
  },
  {
    event: 'completed',
    payload: {
      sessionId: 'session-74cb20858d01aeee',
      correlationId: 'agent-session-74cb20858d01aeee-fc1cc765',
    },
  },
  {
    event: 'done',
    payload: {
      sessionId: 'session-74cb20858d01aeee',
      correlationId: 'agent-session-74cb20858d01aeee-fc1cc765',
    },
  },
]

/** One server-sent event frame, as the sidecar writes it. */
export function frameOf(event: string, sequence: number, payload: unknown): string {
  return `event: ${event}\ndata: ${JSON.stringify({ version: 1, sequence, event, payload })}\n\n`
}

/** The captured turn as the stream body for `sessionId`, with a heartbeat comment after the opening. */
export function capturedStream(sessionId: string): string {
  return CAPTURED_TURN.map((each, index) => {
    const payload: unknown = JSON.parse(JSON.stringify(each.payload).replaceAll(CAPTURED_SESSION, sessionId))
    return frameOf(each.event, index + 1, payload) + (index === 0 ? ': heartbeat\n\n' : '')
  }).join('')
}
