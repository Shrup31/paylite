package com.paylite.ledger.config;

import com.paylite.ledger.exception.LedgerException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.data.domain.Sort;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PaginationAdapterTest {

    private final PaginationAdapter adapter =
            new PaginationAdapter();

    @AfterEach
    void cleanup() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void shouldApplyDefaultPagination() {

        var pageable = adapter.toPageable(
                null,
                null,
                null
        );

        assertEquals(0, pageable.getPageNumber());

        assertEquals(20, pageable.getPageSize());

        assertEquals(
                Sort.Direction.DESC,
                pageable.getSort()
                        .getOrderFor("createdAt")
                        .getDirection()
        );
    }

    @Test
    void shouldRejectOversizedPages() {
        assertThrows(LedgerException.class, () -> adapter.toPageable(0, 101, null));
        assertEquals(100, adapter.toPageable(0, 100, null).getPageSize());
    }

    @Test
    void shouldRejectNegativePageAndNonpositiveSizes() {
        assertThrows(LedgerException.class, () -> adapter.toPageable(-1, 20, null));
        assertThrows(LedgerException.class, () -> adapter.toPageable(0, 0, null));
        assertThrows(LedgerException.class, () -> adapter.toPageable(0, -1, null));
    }

    @Test
    void shouldHandleSingleSortExpression() {

        var request = new MockHttpServletRequest();

        request.addParameter("sort", "amount,asc");

        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(request)
        );

        var pageable = adapter.toPageable(
                0,
                20,
                List.of("amount", "asc")
        );

        assertEquals(
                Sort.Direction.ASC,
                pageable.getSort()
                        .getOrderFor("amount")
                        .getDirection()
        );

        assertNull(
                pageable.getSort().getOrderFor("asc")
        );
    }

    @Test
    void shouldHandleRepeatedSortParameters() {

        var request = new MockHttpServletRequest();

        request.addParameter(
                "sort",
                "createdAt,desc",
                "id,asc"
        );

        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(request)
        );

        var pageable = adapter.toPageable(
                0,
                20,
                List.of("createdAt,desc", "id,asc")
        );

        assertEquals(
                Sort.Direction.DESC,
                pageable.getSort()
                        .getOrderFor("createdAt")
                        .getDirection()
        );

        assertEquals(
                Sort.Direction.ASC,
                pageable.getSort()
                        .getOrderFor("id")
                        .getDirection()
        );

        assertEquals(
                2,
                pageable.getSort().stream().count()
        );
    }
}