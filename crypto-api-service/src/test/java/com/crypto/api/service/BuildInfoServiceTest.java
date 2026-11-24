package com.crypto.api.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.info.BuildProperties;

import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BuildInfoServiceTest {

    @Test
    void combinesBuildVersionWithExplicitRevisionWhenPresent() {
        Properties props = new Properties();
        props.setProperty("version", "1.0.0");
        props.setProperty("revision", "a96a0a75");
        BuildProperties buildProperties = new BuildProperties(props);
        StaticListableBeanFactory factory = new StaticListableBeanFactory(Map.of("buildProperties", buildProperties));
        BuildInfoService service = new BuildInfoService(factory.getBeanProvider(BuildProperties.class));

        assertEquals("1.0.0+a96a0a75", service.getCodeVersion());
    }

    @Test
    void ignoresPlaceholderRevisionAndUsesSystemPropertyRevisionFallback() {
        Properties props = new Properties();
        props.setProperty("version", "1.0.0");
        props.setProperty("revision", "unknown");
        BuildProperties buildProperties = new BuildProperties(props);
        StaticListableBeanFactory factory = new StaticListableBeanFactory(Map.of("buildProperties", buildProperties));
        BuildInfoService service = new BuildInfoService(factory.getBeanProvider(BuildProperties.class));

        String previous = System.getProperty("app.revision");
        try {
            System.clearProperty("app.revision");
            assertEquals("1.0.0", service.getCodeVersion());

            System.setProperty("app.revision", "rev-20261118");
            assertEquals("1.0.0+rev-20261118", service.getCodeVersion());
        } finally {
            if (previous == null) {
                System.clearProperty("app.revision");
            } else {
                System.setProperty("app.revision", previous);
            }
        }
    }
}

