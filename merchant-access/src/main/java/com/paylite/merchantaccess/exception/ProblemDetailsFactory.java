package com.paylite.merchantaccess.exception;

import com.paylite.merchantaccess.filter.CorrelationIdFilter;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.MDC;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.UUID;

@Component
public class ProblemDetailsFactory {

    public ProblemDetail create(
            HttpStatusCode status,
            String code,
            String message,
            HttpServletRequest request
    ) {

        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(
                        status,
                        message
                );

        problem.setType(
                URI.create("about:blank")
        );

        HttpStatus knownStatus =
                HttpStatus.resolve(status.value());

        if (knownStatus != null) {

            problem.setTitle(
                    knownStatus.getReasonPhrase()
            );
        }

        problem.setInstance(
                URI.create(request.getRequestURI())
        );

        problem.setProperty(
                "code",
                code
        );

        String correlationId =
                MDC.get(CorrelationIdFilter.MDC_KEY);

        if (correlationId == null) {

            correlationId =
                    UUID.randomUUID().toString();
        }

        problem.setProperty(
                "correlationId",
                correlationId
        );

        return problem;
    }
}