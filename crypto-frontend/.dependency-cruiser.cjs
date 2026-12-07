/**
 * Module boundaries — docs/frontend-rebuild/02-前端架构设计.md §1.1.
 * Dependencies only point downwards: app → routes → pages → domains → shared.
 * Tests live under tests/ and may import anything; nothing under src/ or scripts/ may import them.
 */
const INDEX = 'index\\.tsx?$'

/** @type {import('dependency-cruiser').IConfiguration} */
module.exports = {
  forbidden: [
    {
      name: 'no-circular',
      severity: 'error',
      comment: 'Circular dependencies make modules impossible to reason about or test in isolation.',
      from: {},
      to: { circular: true },
    },
    {
      name: 'shared-is-business-agnostic',
      severity: 'error',
      from: { path: '^src/shared/' },
      to: { path: '^src/(domains|pages|routes|app)/' },
    },
    {
      name: 'domains-do-not-reach-up',
      severity: 'error',
      from: { path: '^src/domains/' },
      to: { path: '^src/(pages|routes|app)/' },
    },
    {
      name: 'domains-share-only-models',
      severity: 'error',
      comment: 'Another domain is reached only through its model/index.ts (types and pure rules), never its api or ui.',
      from: { path: '^src/domains/([^/]+)/' },
      to: { path: '^src/domains/[^/]+/', pathNot: ['^src/domains/$1/', `^src/domains/[^/]+/model/${INDEX}`] },
    },
    {
      name: 'domain-internals-skip-own-index',
      severity: 'error',
      comment: 'Inside a domain, import the sibling file directly; index.ts is the public face for others.',
      from: { path: '^src/domains/([^/]+)/.+', pathNot: [`^src/domains/[^/]+/${INDEX}`] },
      to: { path: `^src/domains/$1/${INDEX}` },
    },
    {
      name: 'domain-model-is-pure',
      severity: 'error',
      comment: 'model/ holds business types and pure rules: no React, no I/O, no state libraries.',
      from: { path: '^src/domains/[^/]+/model/' },
      to: {
        path: [
          '^src/domains/[^/]+/(api|ui|realtime)/',
          '^src/shared/(ui|charts|lib/(http|realtime|storage))/',
          'node_modules/(react|react-dom|@tanstack|zustand|motion)/',
        ],
      },
    },
    {
      name: 'dto-stays-in-api',
      severity: 'error',
      comment:
        'DTO shapes (api/dto*) are imported only by api/ itself. Re-exporting them from index.ts or api/queries.ts is a red-line violation.',
      from: { path: '^src/', pathNot: ['^src/domains/[^/]+/api/'] },
      to: { path: '^src/domains/[^/]+/api/dto' },
    },
    {
      name: 'api-internals-stay-in-api',
      severity: 'error',
      comment:
        'Outside api/, a domain may reach only query-option entries (queries.ts or *-queries.ts), whose exports are checked by the same factory whitelist. DTOs, endpoints and HTTP readers stay private.',
      from: { path: '^src/domains/([^/]+)/(?!api/)' },
      to: { path: '^src/domains/$1/api/', pathNot: ['^src/domains/$1/api/(?:queries|[a-z][a-z-]*-queries)\\.ts$'] },
    },
    {
      name: 'domain-ui-uses-models',
      severity: 'error',
      from: { path: '^src/domains/[^/]+/ui/' },
      to: { path: '^src/domains/[^/]+/api/(?!(?:queries|[a-z][a-z-]*-queries)\\.ts$)' },
    },
    {
      name: 'only-domain-api-calls-http',
      severity: 'error',
      comment: 'Only domain api/ modules (and the session bootstrap in app/platform.ts) talk to the HTTP client.',
      from: {
        path: '^src/',
        pathNot: ['^src/domains/[^/]+/api/', '^src/shared/lib/http/', '^src/app/platform\\.ts$'],
      },
      to: { path: '^src/shared/lib/http/' },
    },
    {
      name: 'pages-do-not-reach-up',
      severity: 'error',
      from: { path: '^src/pages/' },
      to: { path: '^src/(routes|app)/' },
    },
    {
      name: 'pages-are-independent',
      severity: 'error',
      from: { path: '^src/pages/([^/]+)/' },
      to: { path: '^src/pages/', pathNot: ['^src/pages/$1/'] },
    },
    {
      name: 'pages-are-reached-through-index',
      severity: 'error',
      from: { path: '^src/(routes|app)/' },
      to: { path: '^src/pages/[^/]+/.+', pathNot: [`^src/pages/[^/]+/${INDEX}`] },
    },
    {
      name: 'domains-are-reached-through-index',
      severity: 'error',
      from: { path: '^src/(pages|routes|app)/' },
      to: { path: '^src/domains/[^/]+/.+', pathNot: [`^src/domains/[^/]+/${INDEX}`] },
    },
    {
      name: 'shared-is-reached-through-index',
      severity: 'error',
      from: { path: '^src/(pages|domains|routes|app)/' },
      to: {
        path: '^src/shared/(ui|charts|lib/[^/]+)/.+',
        pathNot: [`^src/shared/(ui|charts|lib/[^/]+)/${INDEX}`],
      },
    },
    {
      name: 'routes-only-use-router-context-from-app',
      severity: 'error',
      comment: 'Routes see the router context type and the workspace shell (through its index), nothing else of app/.',
      from: { path: '^src/routes/' },
      to: { path: '^src/app/', pathNot: ['^src/app/router-context\\.ts$', `^src/app/shell/${INDEX}`] },
    },
    {
      name: 'production-does-not-import-tests',
      severity: 'error',
      comment: 'Tests and their support code live under tests/; production code and gate scripts never depend on them.',
      from: { path: '^(src|scripts)/' },
      to: { path: '^tests/' },
    },
    {
      name: 'production-code-uses-runtime-dependencies',
      severity: 'error',
      comment: 'Code shipped to the browser may not depend on devDependencies.',
      from: { path: '^src/' },
      to: { dependencyTypes: ['npm-dev'], pathNot: ['node_modules/@types/'] },
    },
    {
      name: 'no-unresolvable',
      severity: 'error',
      from: {},
      to: { couldNotResolve: true },
    },
  ],
  options: {
    doNotFollow: { path: 'node_modules' },
    // The test project resolves both aliases (@/ and @test/).
    tsConfig: { fileName: 'tsconfig.test.json' },
    tsPreCompilationDeps: true,
    parser: 'swc',
    enhancedResolveOptions: {
      exportsFields: ['exports'],
      conditionNames: ['import', 'require', 'node', 'default', 'types'],
      extensions: ['.ts', '.tsx', '.js', '.mjs', '.json'],
    },
  },
}
