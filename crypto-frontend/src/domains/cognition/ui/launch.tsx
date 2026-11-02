import { SparkleIcon } from '@phosphor-icons/react/dist/csr/Sparkle'
import { createContext, use } from 'react'

import { Button } from '@/shared/ui'

import { copilotLaunchOf, type CopilotLaunch, type LaunchInput } from '../model/launch'

/**
 * How a page hands something to the investigation: the workspace shell provides it, opens the evidence
 * dock and puts the question in the composer (never sending it). Outside a workspace there is no one to
 * hand it to.
 */
export const CopilotLaunchContext = createContext<((launch: CopilotLaunch) => void) | undefined>(undefined)

/** The investigation's entry for this page; a page outside a workspace gets none. */
export function useLaunchCopilot(): ((input: LaunchInput) => void) | undefined {
  const launch = use(CopilotLaunchContext)
  return launch === undefined
    ? undefined
    : (input) => {
        launch(copilotLaunchOf(input))
      }
}

/** The page header's 研判 action: opens the evidence dock with this page's subject and question. */
export function CopilotLaunchButton({ input }: { input: LaunchInput }): React.JSX.Element | null {
  const launch = useLaunchCopilot()
  if (launch === undefined) return null
  return (
    <Button
      variant="secondary"
      onClick={() => {
        launch(input)
      }}
    >
      <SparkleIcon size={16} aria-hidden="true" />
      研判
    </Button>
  )
}
