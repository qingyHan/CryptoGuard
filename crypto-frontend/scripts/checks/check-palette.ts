import { readJson } from '../lib/json.ts'
import { auditPalette } from './palette-audit.ts'
import { paletteSchema } from './palette.ts'

const lines = auditPalette(readJson('design/palette.json', paletteSchema))
for (const line of lines) {
  const status = line.passed ? 'ok  ' : 'FAIL'
  const note = line.note === undefined ? '' : `  — ${line.note}`
  console.log(
    `${status} ${line.theme.padEnd(5)} ${line.check.padEnd(36)} ${line.value.toFixed(2).padStart(6)} ≥ ${line.limit}${note}`,
  )
}
const failures = lines.filter((line) => !line.passed)
if (failures.length > 0) {
  console.error(`\n${failures.length} palette check(s) failed.`)
  process.exit(1)
}
console.log('\nAll palette checks passed.')
