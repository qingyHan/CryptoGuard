/**
 * The build's configuration, read once and typed. Every other module takes these values from here
 * rather than reading the build environment itself.
 */

/** Where frontend error reports go (VITE_ERROR_REPORTING_URL); undefined sends them nowhere. */
export const errorReportingUrl: string | undefined = (() => {
  const value: unknown = import.meta.env['VITE_ERROR_REPORTING_URL']
  return typeof value === 'string' && value.trim() !== '' ? value.trim() : undefined
})()
