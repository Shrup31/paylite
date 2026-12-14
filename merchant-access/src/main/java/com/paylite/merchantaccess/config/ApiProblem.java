package com.paylite.merchantaccess.config;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/** Documentation only. ProblemDetailsFactory writes the extensions at the top level. */
@Schema(description = "RFC 7807 problem details",
        requiredProperties = {"type", "title", "status", "detail", "instance", "code", "correlationId"})
public record ApiProblem(
        @Schema(example = "about:blank") String type,
        String title,
        int status,
        String detail,
        @Schema(description = "Request path") String instance,
        @Schema(description = "Stable application error code for this response") String code,
        @Schema(description = "Value of the X-Correlation-Id response header") String correlationId,
        @Schema(description = "Field names and validation messages for Bean Validation failures")
        Map<String, String> fieldErrors
) {
}
