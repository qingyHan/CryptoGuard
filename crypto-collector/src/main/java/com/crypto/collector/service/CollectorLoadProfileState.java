package com.crypto.collector.service;

import java.util.List;

record CollectorLoadProfileState(
        List<String> okxSymbols,
        List<String> binanceSymbols,
        List<String> bybitSymbols,
        boolean loadSheddingActive,
        boolean ingressLoadSheddingActive) {

    CollectorLoadProfileState {
        okxSymbols = copyOrEmpty(okxSymbols);
        binanceSymbols = copyOrEmpty(binanceSymbols);
        bybitSymbols = copyOrEmpty(bybitSymbols);
    }

    boolean differsFrom(CollectorLoadProfileState other) {
        return other == null
                || !okxSymbols.equals(other.okxSymbols())
                || !binanceSymbols.equals(other.binanceSymbols())
                || !bybitSymbols.equals(other.bybitSymbols())
                || loadSheddingActive != other.loadSheddingActive()
                || ingressLoadSheddingActive != other.ingressLoadSheddingActive();
    }

    private static List<String> copyOrEmpty(List<String> symbols) {
        return symbols == null ? List.of() : List.copyOf(symbols);
    }
}
