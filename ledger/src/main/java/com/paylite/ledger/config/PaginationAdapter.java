package com.paylite.ledger.config;

import org.springframework.data.domain.PageRequest;
import com.paylite.ledger.exception.LedgerException;
import org.springframework.http.HttpStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Component
public class PaginationAdapter {

    private static final int DEFAULT_PAGE = 0;

    private static final int DEFAULT_SIZE = 20;

    private static final int MAX_SIZE = 100;

    private static final Sort DEFAULT_SORT =
            Sort.by(Sort.Direction.DESC, "createdAt");

    public Pageable toPageable(
            Integer page,
            Integer size,
            List<String> sort) {

        // MVC substitutes annotation defaults for an explicitly empty query value.
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            for (String name : List.of("page", "size")) {
                String value = attrs.getRequest().getParameter(name);
                if (value != null && value.isBlank()) {
                    throw new LedgerException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "Malformed pagination");
                }
            }
        }
        int pageNumber = page == null ? DEFAULT_PAGE : page;
        int pageSize = size == null ? DEFAULT_SIZE : size;
        if (pageNumber < 0 || pageSize < 1 || pageSize > MAX_SIZE) {
            throw new LedgerException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                    "Page must be nonnegative and size must be between 1 and 100");
        }

        Sort sorting = parseSort(
                getSortExpressions(sort)
        );

        return PageRequest.of(
                pageNumber,
                pageSize,
                sorting
        );
    }

    private List<String> getSortExpressions(
            List<String> generatedSort) {

        var attributes =
                RequestContextHolder.getRequestAttributes();

        if (attributes instanceof ServletRequestAttributes request) {

            String[] rawSort = request.getRequest()
                    .getParameterValues("sort");

            if (rawSort != null) {
                return Arrays.asList(rawSort);
            }
        }

        return generatedSort;
    }

    private Sort parseSort(List<String> expressions) {

        if (expressions == null || expressions.isEmpty()) {
            return DEFAULT_SORT;
        }

        List<Sort.Order> orders = new ArrayList<>();

        for (String expression : expressions) {

            if (expression == null || expression.isBlank()) {
                continue;
            }

            List<String> parts = new ArrayList<>(
                    Arrays.stream(expression.split(","))
                            .map(String::trim)
                            .filter(value -> !value.isBlank())
                            .toList()
            );

            if (parts.isEmpty()) {
                continue;
            }

            boolean ignoreCase = false;

            int lastIndex = parts.size() - 1;

            if ("ignorecase".equalsIgnoreCase(
                    parts.get(lastIndex))) {

                ignoreCase = true;
                parts.remove(lastIndex);
            }

            if (parts.isEmpty()) {
                continue;
            }

            Sort.Direction direction = Sort.Direction.ASC;

            lastIndex = parts.size() - 1;

            var parsedDirection =
                    Sort.Direction.fromOptionalString(
                            parts.get(lastIndex)
                    );

            if (parsedDirection.isPresent()) {

                direction = parsedDirection.get();

                parts.remove(lastIndex);
            }

            for (String property : parts) {

                Sort.Order order =
                        new Sort.Order(direction, property);

                if (ignoreCase) {
                    order = order.ignoreCase();
                }

                orders.add(order);
            }
        }

        return orders.isEmpty()
                ? DEFAULT_SORT
                : Sort.by(orders);
    }
}