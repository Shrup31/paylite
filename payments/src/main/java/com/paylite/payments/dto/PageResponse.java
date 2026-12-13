package com.paylite.payments.dto;

import java.util.List;

// Represents the standard paginated response.
public record PageResponse<T>(
        List<T> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
}