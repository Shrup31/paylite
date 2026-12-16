package com.paylite.merchantaccess.config;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.paylite.merchantaccess.dto.request.StrictStringDeserializer;
import com.paylite.merchantaccess.generated.dto.CreateUserRequest;
import com.paylite.merchantaccess.generated.dto.LoginRequest;
import com.paylite.merchantaccess.generated.dto.MerchantRegistrationRequest;
import com.paylite.merchantaccess.generated.dto.RefreshTokenRequest;
import com.paylite.merchantaccess.generated.dto.UpdateUserRequest;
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
                var strings = jackson.getObjectMapper().copy()
                        .registerModule(new SimpleModule().addDeserializer(String.class, new StrictStringDeserializer()))
                        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
                for (var type : List.of(MerchantRegistrationRequest.class, LoginRequest.class, RefreshTokenRequest.class)) {
                    jackson.registerObjectMappersForType(type, mappers -> mappers.put(MediaType.APPLICATION_JSON, strings));
                }
                var strict = strings.copy()
                        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
                jackson.registerObjectMappersForType(CreateUserRequest.class,
                        mappers -> mappers.put(MediaType.APPLICATION_JSON, strict));
                // Jackson only calls setters for present fields. Reject explicit null before mapping to service input.
                var patch = strict.copy().setDefaultSetterInfo(JsonSetter.Value.forValueNulls(Nulls.FAIL));
                jackson.registerObjectMappersForType(UpdateUserRequest.class,
                        mappers -> mappers.put(MediaType.APPLICATION_JSON, patch));
            }
        }
    }
}
