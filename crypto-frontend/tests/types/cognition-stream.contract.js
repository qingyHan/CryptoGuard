// @ts-check

/** @type {import('../../src/contracts/cognition').StreamEnvelope} */
const envelope = { version: 1, sequence: 1, event: 'delta', payload: { text: 'ok' } }
/** @type {import('../../src/contracts/cognition').StreamOptions} */
const options = { onEvent: (event, frame) => `${event}:${frame.sequence}` }
/** @type {import('../../src/contracts/cognition').StreamErrorMetadata} */
const metadata = { streamFallbackAllowed: false, retryAfter: null, streamError: { reason: 'x' } }

/** @type {import('../../src/contracts/cognition').StreamEnvelope} */
// @ts-expect-error stream events are a closed protocol
const invalidEvent = { version: 1, sequence: 1, event: 'unknown' }
/** @type {import('../../src/contracts/cognition').StreamEnvelope} */
// @ts-expect-error sequence must be numeric
const invalidSequence = { version: 1, sequence: '1', event: 'done' }

void envelope
void options
void metadata
void invalidEvent
void invalidSequence
