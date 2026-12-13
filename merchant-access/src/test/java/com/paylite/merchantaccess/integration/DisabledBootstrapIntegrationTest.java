package com.paylite.merchantaccess.integration;

import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.repository.UserRepository;
import com.paylite.merchantaccess.service.PlatformAdminBootstrap;
import com.paylite.merchantaccess.support.TestJwtKeys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:p2_bootstrap_disabled;MODE=PostgreSQL;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS",
        "paylite.auth.bootstrap.enabled=false",
        "paylite.auth.bootstrap.email=ignored@example.test",
        "paylite.auth.bootstrap.password=ignored fixture"
})
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
class DisabledBootstrapIntegrationTest {

    @Autowired UserRepository users;
    @Autowired ApplicationContext context;

    @Test
    void disabledBootstrapDoesNotCreateUsersOrRequireValidCredentials() {
        assertThat(context.getBeansOfType(PlatformAdminBootstrap.class)).isEmpty();
        assertThat(users.existsByRoleName(RoleType.PLATFORM_ADMIN)).isFalse();
    }
}
