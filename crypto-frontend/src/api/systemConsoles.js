import request from '@/utils/request'

export function parseSystemConsoles(raw) {
  const invalid = () => {
    throw new Error('控制台目录格式无效')
  }
  if (!Array.isArray(raw) || raw.length !== 3) invalid()
  return ['flink', 'grafana', 'prometheus'].map((id, index) => {
    const item = raw[index]
    if (!item || item.id !== id || typeof item.name !== 'string' || !item.name.trim()) invalid()
    if (!['CONFIGURED', 'NOT_CONFIGURED', 'INVALID_CONFIGURATION'].includes(item.linkState))
      invalid()
    let consoleUrl = null
    if (item.linkState === 'CONFIGURED') {
      try {
        const url = new URL(item.consoleUrl)
        if (
          !['http:', 'https:'].includes(url.protocol) ||
          url.username ||
          url.password ||
          url.search ||
          url.hash
        )
          invalid()
        consoleUrl = url.href
      } catch {
        invalid()
      }
    } else if (item.consoleUrl != null) invalid()
    if (
      !Array.isArray(item.accessRoles) ||
      item.accessRoles.length !== 2 ||
      !item.accessRoles.includes('ROLE_ADMIN') ||
      !item.accessRoles.includes('ROLE_OPS')
    )
      invalid()
    if (id === 'flink') {
      if (
        item.checkScope !== 'REQUIRED_FLINK_JOBS' ||
        !Number.isSafeInteger(item.checkedAt) ||
        item.checkedAt <= 0 ||
        item.checkedAt > Date.now() + 60000 ||
        ![
          'RUNNING',
          'STARTING',
          'FAILED',
          'STOPPED',
          'DEGRADED',
          'DISCONNECTED',
          'ERROR',
          'UNKNOWN'
        ].includes(item.status)
      )
        invalid()
    } else if (
      item.status !== 'UNKNOWN' ||
      item.checkScope !== 'NOT_CHECKED' ||
      item.checkedAt != null ||
      item.reason !== 'NO_PROBE'
    )
      invalid()
    return {
      id,
      name: item.name,
      status: item.status,
      checkScope: item.checkScope,
      checkedAt: item.checkedAt ?? null,
      consoleUrl,
      linkState: item.linkState
    }
  })
}

export const getSystemConsoles = () =>
  request({
    url: '/admin/system/consoles',
    method: 'get',
    errorFeedback: 'inline'
  }).then(parseSystemConsoles)
