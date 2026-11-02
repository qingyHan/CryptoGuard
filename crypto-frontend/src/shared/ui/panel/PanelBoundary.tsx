import { Component, type ErrorInfo, type ReactNode } from 'react'

import { reportFrontendError } from '@/shared/lib/telemetry'

import { ErrorState } from '../state'

interface PanelBoundaryProps {
  /** The panel's title, naming it in the report and in what the reader is told. */
  title: string
  children: ReactNode
}

interface PanelBoundaryState {
  failed: boolean
}

/**
 * Keeps a panel's own failure inside the panel: the rest of the page goes on, the panel says what
 * happened and can be drawn again. React offers this only as a class.
 */
export class PanelBoundary extends Component<PanelBoundaryProps, PanelBoundaryState> {
  override state: PanelBoundaryState = { failed: false }

  static getDerivedStateFromError(): PanelBoundaryState {
    return { failed: true }
  }

  override componentDidCatch(error: Error, info: ErrorInfo): void {
    reportFrontendError(`panel:${this.props.title}`, error, { componentStack: info.componentStack })
  }

  override render(): ReactNode {
    if (!this.state.failed) return this.props.children
    return (
      <ErrorState
        title="这一块内容出错了"
        onRetry={() => {
          this.setState({ failed: false })
        }}
      >
        页面的其余部分不受影响。重试仍不行时，刷新页面或稍后再看。
      </ErrorState>
    )
  }
}
