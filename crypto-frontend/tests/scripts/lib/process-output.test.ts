import { Buffer } from 'node:buffer'
import { execPath } from 'node:process'
import { setImmediate } from 'node:timers'
import { exec } from 'tinyexec'
import { describe, expect, it } from 'vitest'

const TEXT = '行情/可靠性优化推进—📈.md\0'
const PROCESS_TIMEOUT_MS = 3000

describe('tool process output', () => {
  it.each(['stdout', 'stderr'] as const)(
    'preserves fragmented UTF-8 on %s without changing raw listeners',
    async (channel) => {
      const script = `
      const bytes = Buffer.from(${JSON.stringify(TEXT)});
      const output = process[${JSON.stringify(channel)}];
      output.write(bytes.subarray(0, 1));
      process.stdin.once('end', () => output.write(bytes.subarray(1)));
      process.stdin.resume();
    `
      const command = exec(execPath, ['-e', script], { throwOnError: true, timeout: PROCESS_TIMEOUT_MS })
      const output = command.process?.[channel]
      const input = command.process?.stdin
      if (output === undefined || output === null || input === undefined || input === null) {
        throw new Error('Child process pipes are required')
      }
      let chunks = 0
      let rawBuffers = true
      output.on('data', (chunk: unknown) => {
        chunks += 1
        rawBuffers &&= Buffer.isBuffer(chunk)
        // The child cannot send the remaining bytes until this chunk has reached the reader.
        if (chunks === 1) setImmediate(() => input.end())
      })
      try {
        const result = await command
        expect(chunks).toBeGreaterThanOrEqual(2)
        expect(rawBuffers).toBe(true)
        expect(result[channel]).toBe(TEXT)
      } finally {
        command.kill()
      }
    },
  )

  it('accepts streams whose encoding the caller already selected', async () => {
    const text = '行情\uD800'
    const script = `process.stdout.write(Buffer.from(${JSON.stringify(text)}, 'utf16le')); process.stderr.write(Buffer.from(${JSON.stringify(text)}, 'utf16le'));`
    const command = exec(execPath, ['-e', script], { throwOnError: true, timeout: PROCESS_TIMEOUT_MS })
    const stdout = command.process?.stdout
    const stderr = command.process?.stderr
    if (stdout === undefined || stdout === null || stderr === undefined || stderr === null) {
      throw new Error('Child process pipes are required')
    }
    stdout.setEncoding('utf16le')
    stderr.setEncoding('utf16le')
    try {
      const result = await command
      expect(result.stdout).toBe(text)
      expect(result.stderr).toBe(text)
    } finally {
      command.kill()
    }
  })
})
