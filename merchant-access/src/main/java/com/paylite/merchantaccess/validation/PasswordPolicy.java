package com.paylite.merchantaccess.validation;

import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

@Component
public class PasswordPolicy {

    private static final int MIN_LENGTH = 15;

    private static final int MAX_UTF8_BYTES = 72;


    public void validate(String password) {

        if (password == null || password.isBlank()) {

            throw new ApiException(

                    HttpStatus.BAD_REQUEST,

                    ErrorCode.VALIDATION_ERROR,

                    "Password is required"
            );
        }

        int characterCount =
                password.codePointCount(
                        0,
                        password.length()
                );

        if (characterCount < MIN_LENGTH) {

            throw new ApiException(

                    HttpStatus.BAD_REQUEST,

                    ErrorCode.VALIDATION_ERROR,

                    "Password must contain at least 15 characters"
            );
        }

        int byteLength =
                password.getBytes(
                        StandardCharsets.UTF_8
                ).length;

        if (byteLength > MAX_UTF8_BYTES) {

            throw new ApiException(

                    HttpStatus.BAD_REQUEST,

                    ErrorCode.VALIDATION_ERROR,

                    "Password must not exceed 72 UTF-8 bytes"
            );
        }
    }
}