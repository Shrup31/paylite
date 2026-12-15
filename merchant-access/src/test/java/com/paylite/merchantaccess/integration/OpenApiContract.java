package com.paylite.merchantaccess.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.core.util.Yaml;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder;
import org.springframework.util.AntPathMatcher;

import java.io.IOException;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Check actual MockMvc results against the packaged YAML, including filter-level failures. */
final class OpenApiContract implements MockMvcBuilderCustomizer {

    private final AntPathMatcher matcher = new AntPathMatcher();
    private final JsonNode contract;
    private final ObjectMapper json;

    OpenApiContract(ObjectMapper json) throws IOException {
        this.json = json;
        try (var stream = new ClassPathResource("merchant-access-api-v1.yaml").getInputStream()) {
            contract = Yaml.mapper().readTree(stream);
        }
    }

    static JsonNode resolve(JsonNode document, JsonNode node) {
        if (!node.has("$ref")) {
            return node;
        }
        String ref = node.get("$ref").asText();
        assertThat(ref).startsWith("#/");
        return document.requiredAt(ref.substring(1));
    }

    @Override
    public void customize(ConfigurableMockMvcBuilder<?> builder) {
        builder.alwaysDo(this::checkResponse);
    }

    private void checkResponse(MvcResult result) throws Exception {
        var request = result.getRequest();
        var method = request.getMethod().toLowerCase(Locale.ROOT);
        var operation = contract.required("paths").propertyStream()
                .filter(entry -> matcher.match(entry.getKey(), request.getRequestURI()))
                .map(entry -> entry.getValue().path(method))
                .filter(JsonNode::isObject).findFirst();
        if (operation.isEmpty()) {
            return; // Documentation, out-of-contract probes and test-only routes.
        }
        var response = result.getResponse();
        var status = response.getStatus();
        var documented = resolve(contract, operation.get().required("responses").required(String.valueOf(status)));
        for (var header : documented.required("headers").properties()) {
            String value = response.getHeader(header.getKey());
            assertThat(value).as(header.getKey()).isNotBlank();
            checkValue(resolve(contract, header.getValue()).required("schema"), json.valueToTree(value));
        }
        if (!documented.has("content")) {
            assertThat(status).isEqualTo(204);
            assertThat(response.getContentAsByteArray().length).isZero();
            return;
        }
        var media = MediaType.parseMediaType(response.getContentType());
        var schema = documented.required("content").required(media.getType() + "/" + media.getSubtype())
                .required("schema");
        var body = json.readTree(response.getContentAsByteArray());
        checkValue(schema, body);
        if (status >= 400) {
            assertThat(body.required("status").intValue()).isEqualTo(status);
            assertThat(body.required("correlationId").textValue()).isEqualTo(response.getHeader("X-Correlation-Id"));
            assertThat(documented.required("description").asText()).contains(body.required("code").asText());
        }
    }

    // Never print a request or response value in a failing assertion.
    void checkValue(JsonNode reference, JsonNode value) {
        var schema = resolve(contract, reference);
        if (schema.has("enum")) {
            assertThat(schema.get("enum").valueStream().anyMatch(value::equals)).isTrue();
        }
        switch (schema.required("type").asText()) {
            case "object" -> {
                assertThat(value.isObject()).isTrue();
                schema.path("required").forEach(field -> assertThat(value.hasNonNull(field.asText()))
                        .as(field.asText()).isTrue());
                value.properties().forEach(entry -> {
                    var property = schema.path("properties").path(entry.getKey());
                    if (property.isMissingNode()) {
                        property = schema.required("additionalProperties");
                        assertThat(property.isObject()).as(entry.getKey()).isTrue();
                    }
                    checkValue(property, entry.getValue());
                });
            }
            case "array" -> {
                assertThat(value.isArray()).isTrue();
                assertThat(value.size()).isLessThanOrEqualTo(schema.path("maxItems").asInt(Integer.MAX_VALUE));
                value.forEach(item -> checkValue(schema.required("items"), item));
            }
            case "integer" -> {
                assertThat(value.isIntegralNumber()).isTrue();
                switch (schema.path("format").asText()) {
                    case "int32" -> assertThat(value.canConvertToInt()).isTrue();
                    case "int64", "" -> assertThat(value.canConvertToLong()).isTrue();
                    default -> throw new AssertionError("Unexpected integer format");
                }
                assertThat(value.longValue()).isBetween(schema.path("minimum").asLong(Long.MIN_VALUE),
                        schema.path("maximum").asLong(Long.MAX_VALUE));
            }
            case "boolean" -> assertThat(value.isBoolean()).isTrue();
            case "string" -> {
                assertThat(value.isTextual()).isTrue();
                String text = value.textValue();
                assertThat(text.length()).isBetween(schema.path("minLength").asInt(0),
                        schema.path("maxLength").asInt(Integer.MAX_VALUE));
                if (schema.has("pattern")) {
                    assertThat(text.matches(schema.get("pattern").asText())).isTrue();
                }
                switch (schema.path("format").asText()) {
                    case "uuid" -> assertThat(UUID.fromString(text).toString().equals(text)).isTrue();
                    case "date-time" -> {
                        assertThat(text.endsWith("Z")).isTrue();
                        Instant.parse(text);
                    }
                }
            }
            default -> throw new AssertionError("Unexpected schema type");
        }
    }
}
