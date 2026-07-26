package com.crypto.api.service;

record DqBroadcastResult(
        boolean dqIncidentBroadcasted,
        boolean systemMessageBroadcasted) {
}
