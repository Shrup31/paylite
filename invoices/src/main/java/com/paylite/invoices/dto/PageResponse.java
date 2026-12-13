package com.paylite.invoices.dto;

import org.springframework.data.domain.Page;

import java.util.List;

public record PageResponse<T>(int page, int size, long totalElements, int totalPages, List<T> content) {

    public static <T> PageResponse<T> from(Page<T> result) {
        return new PageResponse<>(result.getNumber(), result.getSize(), result.getTotalElements(),
                result.getTotalPages(), result.getContent());
    }
}
