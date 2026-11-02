/**
 * Serves the built site (dist/) for the visual tests inside the Playwright container, where the
 * project's native build tools cannot run: files as they are, and index.html for any page address the
 * site does not hold, as Nginx does. The tests answer every API request themselves.
 */
import { readFile, stat } from 'node:fs/promises'
import { createServer } from 'node:http'
import { extname, join, normalize } from 'node:path'

const ROOT = join(process.cwd(), 'dist')
const PORT = Number(process.argv[2] ?? '4180')

const TYPES: Readonly<Record<string, string>> = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.woff2': 'font/woff2',
  '.json': 'application/json',
  '.png': 'image/png',
}

async function fileFor(pathname: string): Promise<string> {
  const candidate = normalize(join(ROOT, decodeURIComponent(pathname)))
  if (!candidate.startsWith(ROOT)) return join(ROOT, 'index.html')
  try {
    return (await stat(candidate)).isFile() ? candidate : join(ROOT, 'index.html')
  } catch {
    return join(ROOT, 'index.html')
  }
}

createServer((request, response) => {
  const pathname = new URL(request.url ?? '/', 'http://localhost').pathname
  void fileFor(pathname)
    .then(async (file) => {
      response.writeHead(200, { 'Content-Type': TYPES[extname(file)] ?? 'application/octet-stream' })
      response.end(await readFile(file))
      return undefined
    })
    .catch(() => {
      response.writeHead(500)
      response.end()
    })
}).listen(PORT, '127.0.0.1')
