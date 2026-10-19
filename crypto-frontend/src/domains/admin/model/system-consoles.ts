export type ConsoleStatus =
  'RUNNING' | 'STARTING' | 'FAILED' | 'STOPPED' | 'DEGRADED' | 'DISCONNECTED' | 'ERROR' | 'UNKNOWN'

/** Where a console's link stands: usable, missing, or rejected by the backend as unsafe. */
export type ConsoleLink = { state: 'configured'; url: string } | { state: 'not-configured' } | { state: 'invalid' }

/**
 * One external console. Only Flink is probed (its required jobs); Grafana and Prometheus carry no
 * health at all, and the directory must never make one up.
 */
export interface ConsoleEntry {
  id: 'flink' | 'grafana' | 'prometheus'
  name: string
  status: ConsoleStatus
  /** True when the backend checked this console (Flink's required jobs). */
  probed: boolean
  /** When the check ran, epoch ms; only for probed consoles. */
  checkedAt: number | undefined
  link: ConsoleLink
}

export const CONSOLE_STATUS_LABEL: Readonly<Record<ConsoleStatus, string>> = {
  RUNNING: '必需作业运行中',
  STARTING: '启动中',
  FAILED: '作业失败',
  STOPPED: '已停止',
  DEGRADED: '部分降级',
  DISCONNECTED: '连接失败',
  ERROR: '检查失败',
  UNKNOWN: '未确认',
}

export type ConsoleTone = 'ok' | 'warning' | 'critical' | 'neutral'

/** How a status reads at a glance: running is fine, starting or degraded needs a look, the rest failed. */
export const CONSOLE_STATUS_TONE: Readonly<Record<ConsoleStatus, ConsoleTone>> = {
  RUNNING: 'ok',
  STARTING: 'warning',
  DEGRADED: 'warning',
  FAILED: 'critical',
  STOPPED: 'critical',
  DISCONNECTED: 'critical',
  ERROR: 'critical',
  UNKNOWN: 'neutral',
}

/** What the scope of a console's status means. */
export const consoleScopeText = (entry: ConsoleEntry): string =>
  entry.probed ? '必需 Flink 作业检查' : '未接入健康探针'
