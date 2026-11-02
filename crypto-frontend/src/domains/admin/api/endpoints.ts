import { endpoint } from '@/shared/lib/http'

/** Administrative reads (backend AiConfigurationController, SystemConsoleController); both answer bare JSON. */
export const adminEndpoints = {
  /** ROLE_ADMIN only. */
  aiConfiguration: endpoint('GET', '/admin/settings/ai', { envelope: 'bare' }),
  /** ROLE_ADMIN or ROLE_OPS. */
  systemConsoles: endpoint('GET', '/admin/system/consoles', { envelope: 'bare' }),
}
