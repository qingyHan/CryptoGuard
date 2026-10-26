import type { KnipConfig } from 'knip'

const config: KnipConfig = {
  // Only real entry points (CLI scripts are found through package.json), so unused exports are reported.
  entry: [
    'src/routes/**/*.tsx',
    'tests/**/*.test.{ts,tsx}',
    'tests/e2e/**/*.spec.ts',
    'tests/visual/**/*.spec.ts',
    // Started by playwright.visual.config.ts as its web server, inside the Playwright container.
    'scripts/visual/serve-dist.ts',
  ],
  project: ['src/**/*.{ts,tsx,css}', 'scripts/**/*.ts', 'tests/**/*.{ts,tsx}'],
  ignore: ['src/app/route-tree.gen.ts'],
  compilers: {
    // Follow CSS @import statements so stylesheet-only dependencies (fonts, Tailwind) count as used.
    css: (text: string) =>
      [...text.matchAll(/@import\s+['"]([^'"]+)['"]/g)]
        .map(([, specifier]) => `import '${specifier ?? ''}';`)
        .join('\n'),
  },
  ignoreDependencies: [
    // Spawned by scripts/prepare-git-hooks.ts through node_modules/.bin, not imported.
    'husky',
  ],
}

export default config
