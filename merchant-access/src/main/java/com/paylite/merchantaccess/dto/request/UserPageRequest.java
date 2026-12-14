package com.paylite.merchantaccess.dto.request;

import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ApiException;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.util.MultiValueMap;

import java.util.Set;

public record UserPageRequest(int page, int size, Sort sort) {

    private static final Set<String> PARAMETERS = Set.of("page", "size", "sort");
    private static final Set<String> SORT_FIELDS = Set.of("id", "fullName", "email", "createdAt");

    public static UserPageRequest from(MultiValueMap<String, String> parameters) {
        if (parameters.entrySet().stream()
                .anyMatch(entry -> !PARAMETERS.contains(entry.getKey()) || entry.getValue().size() != 1)) {
            throw invalidPage();
        }

        int page = parseNumber(parameters.getFirst("page"), 0);
        int size = parseNumber(parameters.getFirst("size"), 20);
        if (size < 1 || size > 100) {
            throw invalidPage();
        }

        String sortParameter = parameters.getFirst("sort");
        String[] order = sortParameter == null ? new String[]{"createdAt", "asc"} : sortParameter.split(",", -1);
        if (order.length != 2 || !SORT_FIELDS.contains(order[0])) {
            throw invalidPage();
        }
        Sort.Direction direction = switch (order[1]) {
            case "asc" -> Sort.Direction.ASC;
            case "desc" -> Sort.Direction.DESC;
            default -> throw invalidPage();
        };
        Sort sort = Sort.by(direction, order[0]);
        return new UserPageRequest(page, size, order[0].equals("id") ? sort : sort.and(Sort.by("id")));
    }

    private static int parseNumber(String value, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (!value.matches("[0-9]{1,10}")) {
            throw invalidPage();
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw invalidPage();
        }
    }

    private static ApiException invalidPage() {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Invalid pagination parameters");
    }
}
