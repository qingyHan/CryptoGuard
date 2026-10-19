/**
 * Contract gate for realtime topics: the topic table in src/shared/lib/realtime/topics.ts against
 * the backend's WebSocketPushService (what is sent) and WebSocketConfig (what may be subscribed to).
 *   node scripts/contracts/check-topics.ts
 */
import { readFileSync } from 'node:fs'
import { join } from 'node:path'

import { PUBLIC_TOPICS, SCOPED_SUFFIXES, TOPIC_BASES } from '../../src/shared/lib/realtime/topics.ts'
import { PROJECT_ROOT } from '../lib/files.ts'
import { reconcileTopics } from './topic-reconcile.ts'

const BACKEND = join(PROJECT_ROOT, '..', 'crypto-api-service', 'src', 'main', 'java', 'com', 'crypto', 'api')
const read = (path: string): string => {
  try {
    return readFileSync(join(BACKEND, path), 'utf8')
  } catch (error) {
    throw new Error(`check:topics needs the backend source at ${join(BACKEND, path)}.`, { cause: error })
  }
}

const problems = reconcileTopics(
  { topicBases: TOPIC_BASES, publicTopics: PUBLIC_TOPICS, scopedSuffixes: SCOPED_SUFFIXES },
  read(join('websocket', 'WebSocketPushService.java')),
  read(join('config', 'WebSocketConfig.java')),
)
if (problems.length > 0) {
  for (const problem of problems) console.error(problem)
  process.exit(1)
}
console.log(`Realtime topics match the backend (${String(TOPIC_BASES.length)} topics, push service and ACL).`)
