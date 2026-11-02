import { readJson } from '../lib/json.ts'
import { readProjectFile } from '../lib/files.ts'
import { compareThemeMappings, comparePalette, paletteSchema, type TokenProblem } from './palette.ts'

const palette = readJson('design/palette.json', paletteSchema)
const tokensCss = readProjectFile('src/shared/styles/tokens.css')
const problemsByFile: [string, TokenProblem[]][] = [
  ['tokens.css', comparePalette(tokensCss, palette)],
  ['base.css', compareThemeMappings(readProjectFile('src/shared/styles/base.css'), palette)],
]
const total = problemsByFile.reduce((count, [, problems]) => count + problems.length, 0)

if (total > 0) {
  for (const [file, problems] of problemsByFile) {
    for (const { context, variable, problem } of problems) {
      console.error(`${file}  ${context === '' ? '(top level)' : context}  ${variable}: ${problem}`)
    }
  }
  console.error(`\nThe design tokens differ from the audited palette in ${total} place(s).`)
  console.error('Change design/palette.json first, run `npm run check:palette`, then update tokens.css.')
  process.exit(1)
}
console.log('tokens.css matches the audited palette; base.css maps only declared tokens.')
