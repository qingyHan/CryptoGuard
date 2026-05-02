package com.crypto.api.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DruidConfigPropertiesTest {

    @Test
    void validate_monitorDisabled_allowsBlankPassword() {
        DruidConfigProperties properties = new DruidConfigProperties();
        properties.getStatViewServlet().setEnabled(false);
        properties.getStatViewServlet().setLoginPassword("");

        assertDoesNotThrow(properties::validate);
    }

    @Test
    void validate_monitorEnabled_requiresPassword() {
        DruidConfigProperties properties = new DruidConfigProperties();
        properties.getStatViewServlet().setEnabled(true);
        properties.getStatViewServlet().setLoginPassword(" ");

        assertThrows(IllegalStateException.class, properties::validate);
    }

    @Test
    void validate_monitorEnabled_allowsConfiguredPassword() {
        DruidConfigProperties properties = new DruidConfigProperties();
        properties.getStatViewServlet().setEnabled(true);
        properties.getStatViewServlet().setLoginPassword("strong-druid-password");

        assertDoesNotThrow(properties::validate);
    }
}
