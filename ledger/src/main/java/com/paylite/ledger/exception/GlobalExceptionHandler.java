package com.paylite.ledger.exception;

import jakarta.validation.ConstraintViolationException;

import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.mapping.PropertyReferenceException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;

import org.springframework.security.access.AccessDeniedException;

import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;

import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.Instant;
import java.util.stream.Collectors;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    // ==========================================
    // 1. COMMON PROBLEM RESPONSE
    // ==========================================

    private static ProblemDetail problem(
            HttpStatus status,
            String code,
            String detail) {

        ProblemDetail p =
                ProblemDetail.forStatusAndDetail(
                        status,
                        detail
                );

        p.setTitle(status.getReasonPhrase());
        p.setProperty("code", code);
        // Pass only the application-defined code to the request summary. Details may contain user data.
        if (MDC.get("correlationId") != null && code != null && code.matches("[A-Z0-9_]{1,64}")) {
            MDC.put("ledgerErrorCode", code);
        }
        p.setProperty("correlationId", MDC.get("correlationId"));
        p.setProperty("timestamp", Instant.now());

        return p;
    }

    // ==========================================
    // 2. LEDGER BUSINESS EXCEPTIONS
    // ==========================================

    @ExceptionHandler(LedgerException.class)
    ProblemDetail ledger(LedgerException e) {

        return problem(
                e.getStatus(),
                e.getCode(),
                e.getMessage()
        );
    }

    // ==========================================
    // 3. REQUEST BODY VALIDATION
    // ==========================================

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail validation(
            MethodArgumentNotValidException e) {

        String message = e.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(field ->
                        field.getField()
                                + " "
                                + field.getDefaultMessage()
                )
                .collect(Collectors.joining("; "));

        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED",
                message
        );
    }

    // ==========================================
    // 4. INTERNAL DTO AND AOP VALIDATION
    // ==========================================

    @ExceptionHandler(ConstraintViolationException.class)
    ProblemDetail constraint(
            ConstraintViolationException e) {

        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED",
                e.getMessage()
        );
    }

    // ==========================================
    // 5. OPENAPI METHOD PARAMETER VALIDATION
    // ==========================================

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail methodValidation(
            HandlerMethodValidationException e) {

        // Invalid server response is a server-side error.

        if (e.getStatusCode().is5xxServerError()) {

            logFailure("response_validation_failed", e);

            return problem(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Unexpected error"
            );
        }

        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED",
                "Invalid request parameters"
        );
    }

    // ==========================================
    // 6. MISSING REQUIRED HTTP HEADER
    // ==========================================

    @ExceptionHandler(MissingRequestHeaderException.class)
    ProblemDetail header(
            MissingRequestHeaderException e) {

        return problem(
                HttpStatus.BAD_REQUEST,
                "MISSING_HEADER",
                e.getMessage()
        );
    }

    // ==========================================
    // 7. MISSING REQUIRED QUERY PARAMETER
    // ==========================================

    @ExceptionHandler(
            MissingServletRequestParameterException.class
    )
    ProblemDetail missingParameter(
            MissingServletRequestParameterException e) {

        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED",
                e.getMessage()
        );
    }

    // ==========================================
    // 8. MALFORMED REQUEST
    // ==========================================

    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class
    })
    ProblemDetail malformed(Exception e) {

        return problem(
                HttpStatus.BAD_REQUEST,
                "MALFORMED_REQUEST",
                "Malformed request"
        );
    }

    // ==========================================
    // 9. INVALID SORT FIELD
    // ==========================================

    @ExceptionHandler(PropertyReferenceException.class)
    ProblemDetail sort(Exception e) {

        return problem(
                HttpStatus.BAD_REQUEST,
                "INVALID_SORT",
                "Invalid sort field"
        );
    }

    // ==========================================
    // 10. ACCESS DENIED
    // ==========================================

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail denied(Exception e) {

        return problem(
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                "Access denied"
        );
    }

    // ==========================================
    // 11. RESOURCE NOT FOUND
    // ==========================================

    @ExceptionHandler(NoResourceFoundException.class)
    ProblemDetail notFound(Exception e) {

        return problem(
                HttpStatus.NOT_FOUND,
                "NOT_FOUND",
                "Resource not found"
        );
    }

    // ==========================================
    // 12. METHOD NOT ALLOWED
    // ==========================================

    @ExceptionHandler(
            HttpRequestMethodNotSupportedException.class
    )
    ProblemDetail methodNotAllowed(Exception e) {

        return problem(
                HttpStatus.METHOD_NOT_ALLOWED,
                "METHOD_NOT_ALLOWED",
                "HTTP method is not supported for this resource"
        );
    }

    // ==========================================
    // 13. DATABASE CONSTRAINT VIOLATION
    // ==========================================

    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail integrity(Exception e) {

        return problem(
                HttpStatus.CONFLICT,
                "CONSTRAINT_VIOLATION",
                "Request conflicts with existing data"
        );
    }

    // ==========================================
    // 14. GENERIC UNEXPECTED EXCEPTION
    // ==========================================

    private static void logFailure(String event, Exception e) {
        // Retain a source location without printing exception messages, SQL, or request values.
        String location = "unknown";
        for (StackTraceElement frame : e.getStackTrace()) {
            if (frame.getClassName().startsWith("com.paylite.ledger.")) {
                location = frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber();
                break;
            }
        }
        log.error("event={} exception={} location={}", event, e.getClass().getSimpleName(), location);
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail other(Exception e) {

        logFailure("unexpected_error", e);

        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "Unexpected error"
        );
    }
}