import { endpoint } from '@/shared/lib/http'

/** Storage governance (backend AdminStorageController): ROLE_ADMIN or ROLE_OPS, reads and writes alike. */
export const storageEndpoints = {
  /** Storage in use, the data volume's risk and the latest clean-up run. */
  overview: endpoint('GET', '/admin/storage/overview'),
  /** Storage samples over `days` (1–180), newest first, at most 3000. */
  trend: endpoint('GET', '/admin/storage/usage/trend'),
  policies: endpoint('GET', '/admin/lifecycle/policies'),
  /** Changes a policy's retention days and whether it runs. */
  updatePolicy: endpoint('PUT', '/admin/lifecycle/policies/{policyId}'),
  /** Runs the clean-up of every enabled policy, or a dry run of it. */
  runJob: endpoint('POST', '/admin/lifecycle/jobs/run'),
  /** One run, to follow it until it is over. */
  job: endpoint('GET', '/admin/lifecycle/jobs/{jobId}'),
}
