package com.paylite.merchantaccess.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paylite.merchantaccess.generated.dto.CreateUserRequest;
import com.paylite.merchantaccess.generated.dto.LoginRequest;
import com.paylite.merchantaccess.generated.dto.MerchantRegistrationRequest;
import com.paylite.merchantaccess.generated.dto.RefreshTokenRequest;
import com.paylite.merchantaccess.generated.dto.TokenPair;
import com.paylite.merchantaccess.support.TestJwtKeys;
import io.swagger.v3.core.util.Yaml;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
@Import(OpenApiContract.class)
class GeneratedContractIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private OpenApiContract contract;
    @Autowired private RequestMappingHandlerMapping requestMappingHandlerMapping;

    private static JsonNode source() throws Exception {
        var bytes = Files.readAllBytes(Path.of("../api-spec/merchant-access-api-v1.yaml"));
        assertThat(new ClassPathResource("merchant-access-api-v1.yaml").getContentAsByteArray()).isEqualTo(bytes);
        return Yaml.mapper().readTree(bytes);
    }

    @Test
    void oneExplicitHandlerPerOperationWithGeneratedSignatureAndSecurityBoundary() throws Exception {
        var spec = source();
        var mappings = requestMappingHandlerMapping.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getKey().getPatternValues().stream().anyMatch(path -> path.startsWith("/api/")))
                .toList();
        assertThat(mappings).hasSize(13);
        int operations = 0;
        int protectedOperations = 0;
        for (var path : spec.required("paths").properties()) {
            for (var verb : path.getValue().properties()) {
                operations++;
                var operation = verb.getValue();
                var method = verb.getKey().toUpperCase(Locale.ROOT);
                var matches = mappings.stream().filter(entry -> entry.getKey().getPatternValues().contains(path.getKey())
                        && entry.getKey().getMethodsCondition().getMethods().stream()
                        .anyMatch(m -> m.name().equals(method))).toList();
                assertThat(matches).as("%s %s", method, path.getKey()).hasSize(1);
                var handler = matches.getFirst().getValue();
                var implementation = handler.getMethod();
                assertThat(implementation.getName()).isEqualTo(operation.required("operationId").asText());
                assertThat(implementation.getDeclaringClass()).isEqualTo(handler.getBeanType());
                assertThat(implementation.isAnnotationPresent(RequestMapping.class)).isFalse();
                var api = Class.forName("com.paylite.merchantaccess.generated.api."
                        + operation.required("tags").get(0).asText() + "Api");
                assertThat(api.isAssignableFrom(handler.getBeanType())).isTrue();
                var signature = api.getDeclaredMethod(implementation.getName(), implementation.getParameterTypes());
                assertThat(Modifier.isAbstract(signature.getModifiers())).isTrue();
                assertThat(signature.getGenericReturnType()).isEqualTo(implementation.getGenericReturnType());
                var body = Arrays.stream(signature.getParameters())
                        .filter(parameter -> parameter.isAnnotationPresent(RequestBody.class)).findFirst();
                assertThat(body.isPresent()).isEqualTo(operation.has("requestBody"));
                if (body.isPresent()) {
                    var request = OpenApiContract.resolve(spec, operation.required("requestBody"));
                    assertThat(body.get().isAnnotationPresent(Valid.class)).isTrue();
                    assertThat(body.get().getAnnotation(RequestBody.class).required()).isEqualTo(request.required("required").asBoolean());
                    var type = body.get().getType();
                    var schema = request.requiredAt("/content/application~1json/schema");
                    assertThat(schema.required("$ref").asText()).endsWith("/" + type.getSimpleName());
                    var model = OpenApiContract.resolve(spec, schema);
                    var fields = Arrays.stream(type.getDeclaredFields()).filter(f -> !Modifier.isStatic(f.getModifiers())).toList();
                    assertThat(fields).hasSize(model.required("properties").size());
                    for (var field : fields) {
                        assertThat(model.get("properties").has(field.getName())).isTrue();
                        boolean required = model.path("required").valueStream().anyMatch(n -> field.getName().equals(n.asText()));
                        assertThat(field.isAnnotationPresent(NotBlank.class) || field.isAnnotationPresent(NotNull.class))
                                .as(field.getName()).isEqualTo(required);
                    }
                }
                if (!operation.required("security").isEmpty()) {
                    protectedOperations++;
                    assertThat(operation.at("/security/0/bearerAuth").isArray()).isTrue();
                    mvc.perform(request(org.springframework.http.HttpMethod.valueOf(method), path.getKey(), UUID.randomUUID()))
                            .andExpect(status().isUnauthorized());
                }
            }
        }
        assertThat(operations).isEqualTo(13);
        assertThat(protectedOperations).isEqualTo(8);
    }

    @Test
    void swaggerServesTheApprovedContractAndUiResources() throws Exception {
        var spec = source();
        mvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        var config = json.readTree(mvc.perform(get("/v3/api-docs/swagger-config"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertThat(config.path("url").asText()).isEqualTo("/v3/api-docs");
        var docs = json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        assertThat(docs.required("paths").size()).isEqualTo(12);
        assertThat(docs.at("/components/schemas").size()).isEqualTo(20);
        for (var path : spec.required("paths").properties()) {
            for (var operation : path.getValue().properties()) {
                var published = docs.get("paths").required(path.getKey()).required(operation.getKey());
                for (var field : List.of("operationId", "security", "responses", "parameters", "requestBody")) {
                    assertThat(published.path(field)).as("%s %s", path.getKey(), field)
                            .isEqualTo(operation.getValue().path(field));
                }
            }
        }
        for (var section : spec.required("components").properties()) {
            for (var entry : section.getValue().properties()) {
                var published = (ObjectNode) docs.get("components").required(section.getKey()).required(entry.getKey());
                var approved = (ObjectNode) entry.getValue();
                // Swagger sorts required property names. Their order has no schema meaning.
                if (approved.path("required").isArray()) {
                    assertThat(published.required("required").valueStream().toList())
                            .containsExactlyInAnyOrderElementsOf(approved.get("required").valueStream().toList());
                    published = published.deepCopy().without("required");
                    approved = approved.deepCopy().without("required");
                }
                assertThat(published).as(entry.getKey()).isEqualTo(approved);
            }
        }
    }

    @Test
    void pageSchemaEnforcesIntegerWidthsAndRequiredBooleanFlags() throws Exception {
        var schema = source().requiredAt("/components/schemas/UserPage");
        assertThat(schema.required("required").valueStream().map(JsonNode::asText).toList())
                .containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages", "first", "last");
        for (var field : List.of("page", "size", "totalPages")) {
            assertThat(schema.at("/properties/" + field + "/format").asText()).isEqualTo("int32");
        }
        assertThat(schema.at("/properties/totalElements/format").asText()).isEqualTo("int64");
        var valid = json.createObjectNode().put("page", Integer.MAX_VALUE).put("size", 100)
                .put("totalElements", 100L * Integer.MAX_VALUE).put("totalPages", Integer.MAX_VALUE)
                .put("first", false).put("last", true);
        valid.putArray("content");
        contract.checkValue(schema, valid);
        for (var flag : List.of("first", "last")) {
            assertThatThrownBy(() -> contract.checkValue(schema, valid.deepCopy().without(flag)))
                    .isInstanceOf(AssertionError.class);
            assertThatThrownBy(() -> contract.checkValue(schema, valid.deepCopy().put(flag, "true")))
                    .isInstanceOf(AssertionError.class);
        }
        var int32 = json.createObjectNode().put("type", "integer").put("format", "int32");
        assertThatThrownBy(() -> contract.checkValue(int32, json.valueToTree(1L + Integer.MAX_VALUE)))
                .isInstanceOf(AssertionError.class);
        var oversized = java.math.BigInteger.valueOf(Long.MAX_VALUE).add(java.math.BigInteger.ONE);
        assertThatThrownBy(() -> contract.checkValue(schema, valid.deepCopy().put("totalElements", oversized)))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void generatedModelsRedactSecretsWithoutSuppressingTokenResponses() throws Exception {
        var secret = UUID.randomUUID().toString();
        var tokens = new TokenPair(secret, secret, TokenPair.TokenTypeEnum.BEARER, 300L);
        for (var input : List.of(new CreateUserRequest("a", "a", secret, "MERCHANT_ADMIN"),
                new LoginRequest("a", secret), new MerchantRegistrationRequest("a", "a", "b", "b", secret),
                new RefreshTokenRequest(secret))) {
            assertThat(input.toString().contains(secret)).isFalse();
            if (input instanceof RefreshTokenRequest) {
                // Its only field is write-only, so Jackson has no serializable properties.
                assertThat(json.getSerializationConfig().introspect(json.constructType(input.getClass()))
                        .findProperties()).noneMatch(property -> property.couldSerialize());
            } else {
                assertThat(json.writeValueAsString(input).contains(secret)).isFalse();
            }
        }
        assertThat(tokens.toString().contains(secret)).isFalse();
        JsonNode response = json.valueToTree(tokens);
        assertThat(secret.equals(response.required("accessToken").textValue())).isTrue();
        assertThat(secret.equals(response.required("refreshToken").textValue())).isTrue();
    }
}
