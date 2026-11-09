package com.crypto.api.cognition.routing;

/** Wire scopes shared by the Java gateway and the Python agent. */
public enum CognitionPrincipalScope {
    CHAT("agent.chat"),
    SESSIONS("agent.sessions");

    private final String wireValue;

    CognitionPrincipalScope(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }
}
