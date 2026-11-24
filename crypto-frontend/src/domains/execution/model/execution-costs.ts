// An integer bps rate must stay below 100% so that a sell's effective price remains positive.
export const MAX_SLIPPAGE_BPS = 10_000 - 1
