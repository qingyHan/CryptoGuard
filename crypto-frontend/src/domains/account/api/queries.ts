import { mutationOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { register, toRegisterFailure, type NewAccount } from './account-api'

/** Creates an account. It does not touch the session; failures reach the caller as RegisterFailure. */
const registerMutation = (platform: Platform) =>
  mutationOptions({
    mutationKey: ['account', 'register'],
    mutationFn: async (account: NewAccount) => {
      try {
        return await register(clientOf(platform.transport), account)
      } catch (error) {
        throw toRegisterFailure(error)
      }
    },
  })

export const accountMutations = { register: registerMutation }
