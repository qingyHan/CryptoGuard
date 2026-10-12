// @ts-check

/** @type {import('../../src/contracts/monitor').DataFlowOverview} */
const overview = {
  kafka: { status: 'RUNNING' },
  flink: { status: 'RUNNING', runningJobs: 1 },
  clickhouse: { status: 'UNKNOWN' }
}

void overview
