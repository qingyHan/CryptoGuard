package com.crypto.api.port.outbound;

/** Supplies immutable build identity for reproducibility and audit records. */
public interface BuildIdentityProvider {

    String getCodeVersion();

    String getBuildTime();
}
