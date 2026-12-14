package com.paylite.merchantaccess.dto.response;

import java.util.List;

public record UserPage(List<UserView> content, int page, int size, long totalElements, long totalPages) {
}
