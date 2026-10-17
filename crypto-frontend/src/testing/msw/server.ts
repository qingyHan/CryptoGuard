import { setupServer } from 'msw/node'

import { guardUnhandledRequests } from './unhandled-requests'

/**
 * Network-level API mock shared by every component test. Tests register the handlers they need
 * with `server.use(...)`.
 */
export const server = setupServer()

/**
 * setup.ts asserts after every test that no request went unanswered, so a component can never
 * silently talk to an unmocked endpoint — even when it catches the resulting network error.
 */
export const unhandledRequests = guardUnhandledRequests(server)
