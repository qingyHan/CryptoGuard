/** Orders local request starts and completed writes without mixing browser and server clocks. */
let sequence = 0

export const nextObservation = (): number => ++sequence
