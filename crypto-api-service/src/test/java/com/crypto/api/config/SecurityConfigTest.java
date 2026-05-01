package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SecurityConfigTest {

    @Test
    void swaggerShouldBePrivateUnlessExplicitlyEnabled() throws NoSuchFieldException {
        Field field = SecurityConfig.class.getDeclaredField("swaggerEnabled");
        Value value = field.getAnnotation(Value.class);

        assertEquals("${springdoc.swagger-ui.enabled:false}", value.value());
    }
}
