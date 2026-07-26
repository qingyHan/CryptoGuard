package com.crypto.api.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AuthBootstrapInitializerTest {

    @Test
    void validateAdminBootstrap_allowsLocalDefaultOutsideProd() {
        assertDoesNotThrow(() ->
                AuthBootstrapInitializer.validateAdminBootstrapConfigForStartup(
                        List.of("dev"), "admin123456"));
    }

    @Test
    void validateAdminBootstrap_allowsBlankPasswordToSkipBootstrapInProd() {
        assertDoesNotThrow(() ->
                AuthBootstrapInitializer.validateAdminBootstrapConfigForStartup(
                        List.of("prod"), "   "));
    }

    @Test
    void validateAdminBootstrap_allowsStrongPasswordInProd() {
        assertDoesNotThrow(() ->
                AuthBootstrapInitializer.validateAdminBootstrapConfigForStartup(
                        List.of("prod"), "prod-admin-password-rotated-2026"));
    }

    @Test
    void validateAdminBootstrap_rejectsLocalDefaultInProd() {
        assertThrows(IllegalStateException.class, () ->
                AuthBootstrapInitializer.validateAdminBootstrapConfigForStartup(
                        List.of("prod"), "admin123456"));
    }

    @Test
    void validateAdminBootstrap_rejectsPlaceholderPatternsInProd() {
        assertThrows(IllegalStateException.class, () ->
                AuthBootstrapInitializer.validateAdminBootstrapConfigForStartup(
                        List.of("production"), "replace_with_admin_password"));
    }
}
