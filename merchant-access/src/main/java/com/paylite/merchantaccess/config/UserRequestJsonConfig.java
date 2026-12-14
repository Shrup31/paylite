package com.paylite.merchantaccess.config;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.paylite.merchantaccess.dto.request.CreateUserRequest;
import com.paylite.merchantaccess.dto.request.UpdateUserRequest;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

@Configuration(proxyBeanMethods = false)
class UserRequestJsonConfig implements WebMvcConfigurer {

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        for (var converter : converters) {
            if (converter instanceof MappingJackson2HttpMessageConverter jackson) {
                var strict = jackson.getObjectMapper().copy()
                        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
                jackson.registerObjectMappersForType(CreateUserRequest.class,
                        mappers -> mappers.put(MediaType.APPLICATION_JSON, strict));
                jackson.registerObjectMappersForType(UpdateUserRequest.class,
                        mappers -> mappers.put(MediaType.APPLICATION_JSON, strict));
            }
        }
    }
}
