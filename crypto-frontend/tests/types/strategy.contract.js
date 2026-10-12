/** @type {import('../../src/contracts/strategy').StrategyActionResponse} */
const action = { data: null, message: 'updated' }
void action

/** @type {import('../../src/contracts/strategy').StrategyActionResponse} */
// @ts-expect-error delete/toggle responses do not carry a strategy record.
const invalidAction = { data: { id: 1 } }
void invalidAction
