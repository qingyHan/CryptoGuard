const normalizeRole = (role) => {
  const normalized = String(role || '')
    .trim()
    .toUpperCase()
  if (!normalized) return ''
  return normalized.startsWith('ROLE_') ? normalized : `ROLE_${normalized}`
}

export const canAccessRouteMeta = (meta, userRoles) => {
  const requiredRoles = Array.isArray(meta?.roles) ? meta.roles : []
  if (requiredRoles.length === 0) return true
  const ownedRoles = new Set(
    (Array.isArray(userRoles) ? userRoles : []).map(normalizeRole).filter(Boolean)
  )
  return requiredRoles.map(normalizeRole).some((role) => ownedRoles.has(role))
}
