package com.paylite.merchantaccess.dto.response;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserPageTest {

    @Test
    void emptyTenantHasNoPagesAndOnlyIndexZeroIsFirst() {
        var first = new UserPage(List.of(), 0, 20, 0L);
        assertThat(first.totalPages()).isZero();
        assertThat(first.first()).isTrue();
        assertThat(first.last()).isTrue();
        var beyond = new UserPage(List.of(), 1, 20, 0L);
        assertThat(beyond.totalPages()).isZero();
        assertThat(beyond.first()).isFalse();
        assertThat(beyond.last()).isTrue();
    }

    @Test
    void longTotalsAndPartialFinalPageReachTheInt32BoundaryExactly() {
        long total = 100L * Integer.MAX_VALUE - 1;
        var page = new UserPage(List.of(), Integer.MAX_VALUE - 2, 100, total);
        assertThat(page.totalElements()).isEqualTo(total);
        assertThat(page.totalPages()).isEqualTo(Integer.MAX_VALUE);
        assertThat(page.last()).isFalse();
        assertThat(new UserPage(List.of(), Integer.MAX_VALUE - 1, 100, total).last()).isTrue();
        assertThat(new UserPage(List.of(), Integer.MAX_VALUE, 100, total).last()).isTrue();
    }

    @Test
    void unrepresentablePageCountsFailInsteadOfWrappingOrSaturating() {
        for (long total : List.of(100L * Integer.MAX_VALUE + 1, Long.MAX_VALUE)) {
            var page = new UserPage(List.of(), 0, 100, total);
            assertThatThrownBy(page::totalPages).isInstanceOf(ArithmeticException.class);
        }
    }
}
