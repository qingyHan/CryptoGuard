package com.crypto.api.cognition.routing;

/** Java 网关与 Python Agent 共用的签名用途值。 */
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
