package com.paylite.merchantaccess.config;

import io.swagger.v3.core.util.Yaml;
import io.swagger.v3.oas.models.OpenAPI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    @Bean
    OpenAPI merchantAccessContract() throws IOException {
        try (var input = new ClassPathResource("merchant-access-api-v1.yaml").getInputStream()) {
            return Yaml.mapper().readValue(input, OpenAPI.class);
        }
    }
}
