/** @type {import('../../src/contracts/http').ApiResponse<{records: {id: number}[], total: number}>} */
const response = { code: 200, data: { records: [], total: 0 }, message: null }
if (response.data) response.data.records.push({ id: 1 })

/** @type {import('../../src/contracts/http').PageResult<{id: number}>} */
const page = { records: [], total: 0, current: 1, size: 20 }
page.records.push({ id: 2 })

// @ts-expect-error page totals are numeric, not transport strings.
page.total = '2'
