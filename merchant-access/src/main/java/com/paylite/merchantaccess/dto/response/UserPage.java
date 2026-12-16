package com.paylite.merchantaccess.dto.response;

import java.util.List;

public record UserPage(List<UserView> content, int page, int size, long totalElements) {

    public int totalPages() {
        // An unrepresentable count must reach the existing sanitized 500 handler.
        return Math.toIntExact(Math.ceilDiv(totalElements, size));
    }

    public boolean first() {
        return page == 0;
    }

    public boolean last() {
        // Avoid incrementing a page index that may already be Integer.MAX_VALUE.
        return page >= totalPages() - 1;
    }
}
