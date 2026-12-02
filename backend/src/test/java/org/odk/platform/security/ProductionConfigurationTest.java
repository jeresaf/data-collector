package org.odk.platform.security;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProductionConfigurationTest {
    @Test
    void productionProfileSuppressesHealthDetailsAndVerboseDiagnostics() throws Exception {
        var documents = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"));
        var prod = documents.stream()
                .filter(doc -> "prod".equals(doc.getProperty("spring.config.activate.on-profile")))
                .findFirst().orElseThrow();
        assertEquals("never", prod.getProperty("management.endpoint.health.show-details"));
        assertEquals("INFO", prod.getProperty("logging.level.org.odk.platform"));
        assertEquals("WARN", prod.getProperty("logging.level.org.springframework.security"));
        assertEquals("WARN", prod.getProperty("logging.level.org.hibernate.SQL"));
        assertEquals("WARN", prod.getProperty("logging.level.org.hibernate.type.descriptor.sql.BasicBinder"));
        assertEquals("WARN", prod.getProperty("logging.level.org.hibernate.orm.jdbc.bind"));
        assertEquals(true, prod.getProperty("spring.flyway.clean-disabled"));
    }
}
