package com.paylite.merchantaccess.exception;

import com.paylite.merchantaccess.enums.ErrorCode;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;

import org.springframework.web.bind.MethodArgumentNotValidException;

import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;

import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.Map;
import java.util.TreeMap;

@RestControllerAdvice
public class GlobalExceptionHandler
        extends ResponseEntityExceptionHandler {

    private static final Logger log =
            LoggerFactory.getLogger(
                    GlobalExceptionHandler.class
            );

    private final ProblemDetailsFactory problemFactory;


    public GlobalExceptionHandler(
            ProblemDetailsFactory problemFactory
    ) {

        this.problemFactory = problemFactory;
    }


    // Business exceptions
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemDetail> handleApiException(
            ApiException exception,
            HttpServletRequest request
    ) {

        ProblemDetail problem =
                problemFactory.create(

                        exception.getStatus(),

                        exception.getErrorCode().name(),

                        exception.getMessage(),

                        request
                );

        if (exception instanceof RequestValidationException validation) {
            problem.setProperty("fieldErrors", validation.fieldErrors());
        }

        return ResponseEntity
                .status(exception.getStatus())

                .contentType(
                        MediaType.APPLICATION_PROBLEM_JSON
                )

                .body(problem);
    }


    // Bean Validation errors
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request
    ) {

        Map<String, String> fieldErrors =
                new TreeMap<>();

        exception.getBindingResult()
                .getFieldErrors()
                .forEach(error ->

                        fieldErrors.putIfAbsent(

                                error.getField(),

                                error.getDefaultMessage()
                                        == null

                                        ? "Invalid value"

                                        : error.getDefaultMessage()
                        )
                );

        ProblemDetail problem =
                problemFactory.create(

                        HttpStatus.BAD_REQUEST,

                        ErrorCode.VALIDATION_ERROR.name(),

                        "Request validation failed",

                        getServletRequest(request)
                );

        problem.setProperty(
                "fieldErrors",
                fieldErrors
        );

        return ResponseEntity

                .badRequest()

                .contentType(
                        MediaType.APPLICATION_PROBLEM_JSON
                )

                .body(problem);
    }


    // Invalid JSON or unexpected JSON fields
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException exception,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request
    ) {

        ProblemDetail problem =
                problemFactory.create(

                        HttpStatus.BAD_REQUEST,

                        ErrorCode.VALIDATION_ERROR.name(),

                        "Malformed or unsupported JSON request",

                        getServletRequest(request)
                );

        return ResponseEntity

                .badRequest()

                .contentType(
                        MediaType.APPLICATION_PROBLEM_JSON
                )

                .body(problem);
    }


    // Other Spring MVC errors
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception exception,
            Object body,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request
    ) {

        String code;

        String message;

        if (status.is5xxServerError()) {

            code = ErrorCode.INTERNAL_SERVER_ERROR.name();

            message = "An unexpected error occurred";

        } else if (status.value() == 400) {

            code = ErrorCode.VALIDATION_ERROR.name();

            message = "Invalid request";

        } else {

            code = "HTTP_" + status.value();

            message = "Request could not be processed";
        }

        ProblemDetail problem =
                problemFactory.create(

                        status,

                        code,

                        message,

                        getServletRequest(request)
                );

        HttpHeaders responseHeaders =
                new HttpHeaders();

        responseHeaders.putAll(headers);

        responseHeaders.setContentType(
                MediaType.APPLICATION_PROBLEM_JSON
        );

        return super.handleExceptionInternal(

                exception,

                problem,

                responseHeaders,

                status,

                request
        );
    }


    // Unexpected application exceptions
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpectedException(
            Exception exception,
            HttpServletRequest request
    ) {

        if (exception instanceof AccessDeniedException denied) {
            throw denied;
        }
        if (exception instanceof AuthenticationException unauthenticated) {
            throw unauthenticated;
        }
        // Do not log arbitrary exception messages
        // or request contents containing credentials.

        log.error(
                "Unexpected application error: {}",
                exception.getClass().getSimpleName()
        );

        ProblemDetail problem =
                problemFactory.create(

                        HttpStatus.INTERNAL_SERVER_ERROR,

                        ErrorCode.INTERNAL_SERVER_ERROR.name(),

                        "An unexpected error occurred",

                        request
                );

        return ResponseEntity

                .status(
                        HttpStatus.INTERNAL_SERVER_ERROR
                )

                .contentType(
                        MediaType.APPLICATION_PROBLEM_JSON
                )

                .body(problem);
    }


    private HttpServletRequest getServletRequest(
            WebRequest request
    ) {

        return ((ServletWebRequest) request)
                .getRequest();
    }
}
