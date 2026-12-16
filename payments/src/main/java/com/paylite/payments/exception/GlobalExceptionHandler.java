package com.paylite.payments.exception;

import jakarta.validation.ConstraintViolationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.net.URI;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger LOGGER =
            LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // Handles payment-related business exceptions.
    @ExceptionHandler(PaymentException.class)
    public ProblemDetail handlePaymentException(
            PaymentException exception
    ) {
        return createProblem(
                exception.getStatus(),
                exception.getCode(),
                exception.getMessage()
        );
    }

    // Handles request body validation failures.
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationException(
            MethodArgumentNotValidException exception
    ) {
        return createProblem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED",
                "One or more request fields are invalid."
        );
    }

    // Handles request parameter validation failures.
    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(
            ConstraintViolationException exception
    ) {
        boolean historyRequest = exception.getConstraintViolations()
                .stream()
                .anyMatch(violation -> violation.getPropertyPath()
                        .toString()
                        .startsWith("getPaymentHistory."));

        return createProblem(
                HttpStatus.BAD_REQUEST,
                historyRequest ? "INVALID_FILTER" : "VALIDATION_FAILED",
                "One or more request parameters are invalid."
        );
    }

    // Handles missing required request headers.
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ProblemDetail handleMissingHeader(
            MissingRequestHeaderException exception
    ) {
        return createProblem(
                HttpStatus.BAD_REQUEST,
                "MISSING_HEADER",
                "A required request header is missing."
        );
    }

    // Handles malformed JSON request bodies.
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleMalformedRequest(
            HttpMessageNotReadableException exception
    ) {
        return createProblem(
                HttpStatus.BAD_REQUEST,
                "INVALID_REQUEST_BODY",
                "The request body is missing or malformed."
        );
    }

    // Handles invalid path and request parameter types.
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(
            MethodArgumentTypeMismatchException exception
    ) {
        return createProblem(
                HttpStatus.BAD_REQUEST,
                "INVALID_PARAMETER",
                "A request parameter has an invalid value."
        );
    }

    // Handles unexpected errors without exposing sensitive information.
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpectedException(
            Exception exception
    ) {
        if (exception instanceof ErrorResponse error) {
            return createProblem(
                    error.getStatusCode(),
                    "HTTP_" + error.getStatusCode().value(),
                    "Request could not be processed."
            );
        }

        LOGGER.error(
                "Unexpected payment error: {}",
                exception.getClass().getSimpleName()
        );

        return createProblem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "An unexpected error occurred."
        );
    }

    // Builds a standardized RFC7807 error response.
    private ProblemDetail createProblem(
            HttpStatusCode status,
            String code,
            String detail
    ) {
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(status, detail);

        problem.setType(URI.create("about:blank"));

        problem.setProperty("code", code);
        problem.setProperty(
                "correlationId",
                MDC.get("correlationId")
        );

        return problem;
    }
}