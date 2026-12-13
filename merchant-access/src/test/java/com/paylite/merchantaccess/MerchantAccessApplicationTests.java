package com.paylite.merchantaccess;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import com.paylite.merchantaccess.support.TestJwtKeys;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
class MerchantAccessApplicationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void liquibaseTracksExactlyTheExistingChangesetsAndRequiredConstraints() {
        assertThat(jdbcTemplate.queryForList("""
                SELECT id FROM MERCHANT_ACCESS.DATABASECHANGELOG ORDER BY orderexecuted
                """, String.class)).containsExactly("001-create-tables", "002-seed-roles-permissions");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT locked FROM MERCHANT_ACCESS.DATABASECHANGELOGLOCK WHERE id = 1
                """, Boolean.class)).isFalse();
        assertThat(jdbcTemplate.queryForList("""
                SELECT LOWER(constraint_name) || ':' || constraint_type
                FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS
                WHERE LOWER(constraint_schema) = 'merchant_access'
                """, String.class)).contains(
                "uq_merchants_email:UNIQUE", "uq_users_email:UNIQUE", "ck_merchants_status:CHECK",
                "fk_users_merchant:FOREIGN KEY", "fk_users_role:FOREIGN KEY", "ck_users_failed:CHECK",
                "fk_rp_role:FOREIGN KEY", "fk_rp_permission:FOREIGN KEY", "fk_refresh_user:FOREIGN KEY");
    }


    @Test
    void healthEndpointShouldReturnUp() throws Exception {

        mockMvc.perform(

                        get("/api/health")

                )

                .andExpect(
                        status().isOk()
                )

                .andExpect(
                        jsonPath("$.module")
                                .value("merchant-access")
                )

                .andExpect(
                        jsonPath("$.status")
                                .value("UP")
                );
    }


    @Test
    void liquibaseShouldCreateRequiredTables() {

        Integer tableCount =
                jdbcTemplate.queryForObject(

                        """
                        SELECT COUNT(*)
                        FROM INFORMATION_SCHEMA.TABLES
                        WHERE LOWER(TABLE_SCHEMA) = 'merchant_access'
                          AND LOWER(TABLE_NAME) IN (
                              'merchants',
                              'users',
                              'roles',
                              'permissions',
                              'role_permissions',
                              'refresh_tokens',
                              'audit_events'
                          )
                        """,

                        Integer.class
                );

        assertEquals(
                Integer.valueOf(7),
                tableCount
        );
    }


    @Test
    void seedDataShouldContainExpectedRolesAndPermissions() {

        Integer roleCount =
                jdbcTemplate.queryForObject(

                        "SELECT COUNT(*) FROM MERCHANT_ACCESS.ROLES",

                        Integer.class
                );

        Integer permissionCount =
                jdbcTemplate.queryForObject(

                        "SELECT COUNT(*) FROM MERCHANT_ACCESS.PERMISSIONS",

                        Integer.class
                );

        Integer mappingCount =
                jdbcTemplate.queryForObject(

                        "SELECT COUNT(*) FROM MERCHANT_ACCESS.ROLE_PERMISSIONS",

                        Integer.class
                );

        assertEquals(
                Integer.valueOf(3),
                roleCount
        );

        assertEquals(
                Integer.valueOf(18),
                permissionCount
        );

        assertEquals(
                Integer.valueOf(26),
                mappingCount
        );
    }
}
