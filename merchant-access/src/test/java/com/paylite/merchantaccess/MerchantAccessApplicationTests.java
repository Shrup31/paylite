package com.paylite.merchantaccess;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MerchantAccessApplicationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;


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