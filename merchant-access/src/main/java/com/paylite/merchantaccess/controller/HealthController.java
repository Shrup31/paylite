package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.config.ApiProblem;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api")
public class HealthController {

    @ApiResponse(responseCode = "200", description = "Module name and UP status",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(type = "object", additionalPropertiesSchema = String.class)))
    @ApiResponse(responseCode = "401", description = "INVALID_TOKEN if an invalid Bearer token is supplied",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @GetMapping("/health")
    public Map<String, String> health() {

        return Map.of(
                "module", "merchant-access",
                "status", "UP"
        );
    }
}
