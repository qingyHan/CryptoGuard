/** Build output conventions shared by the build step that precompresses dist/ and by the bundle budget that measures it. */
export const COMPRESSIBLE = /\.(js|css|html|svg|json|txt)$/

export const GZIP_LEVEL = 9

export function compressedPath(file: string): string {
  return `${file}.gz`
}

/** Build facts that must not be deployed (the manifest) live here, outside dist/. */
export const BUILD_REPORT_DIR = 'build-report'
export const MANIFEST_PATH = `${BUILD_REPORT_DIR}/manifest.json`
