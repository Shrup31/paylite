package com.paylite.merchantaccess.dto.response;

public record TokenPair(String accessToken, String refreshToken, String tokenType, long expiresIn) {

    @Override
    public String toString() {
        return "TokenPair[REDACTED]";
    }
}
