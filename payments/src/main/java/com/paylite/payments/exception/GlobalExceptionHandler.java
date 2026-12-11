package com.paylite.payments.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;


//Converts application exceptions into standardized problem details.
@RestControllerAdvice
public class GlobalExceptionHandler {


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


     //Handles request body validation failures.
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


     //Handles malformed JSON request bodies.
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


     //Handles invalid path and request parameter types.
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


     //Builds a standardized error response.
    private ProblemDetail createProblem(
            HttpStatus status,
            String code,
            String detail
    ) {
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(status, detail);

        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", code);

        return problem;
    }
}