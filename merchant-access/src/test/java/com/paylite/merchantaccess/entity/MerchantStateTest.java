package com.paylite.merchantaccess.entity;

import com.paylite.merchantaccess.enums.MerchantStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static com.paylite.merchantaccess.enums.MerchantStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class MerchantStateTest {
    private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant FIXTURE_TRANSITION = CREATED.plusSeconds(1);
    private static final Instant ATTEMPT = CREATED.plusSeconds(2);

    static Stream<Arguments> allTransitions() {
        Map<MerchantStatus, Set<MerchantStatus>> allowed = Map.of(
                PENDING, Set.of(ACTIVE, REJECTED),
                ACTIVE, Set.of(SUSPENDED),
                SUSPENDED, Set.of(ACTIVE),
                REJECTED, Set.of()
        );
        return Arrays.stream(MerchantStatus.values())
                .flatMap(from -> Arrays.stream(MerchantStatus.values())
                        .map(to -> Arguments.of(from, to, allowed.get(from).contains(to))));
    }

    @ParameterizedTest(name = "{0} to {1}")
    @MethodSource("allTransitions")
    void transitionChangesStatusAndTimestampOnlyWhenAllowed(
            MerchantStatus from, MerchantStatus to, boolean allowed
    ) {
        Merchant merchant = merchantIn(from);
        Instant before = merchant.getUpdatedAt();
        assertEquals(from, merchant.getStatus());
        assertEquals(from == PENDING ? CREATED : FIXTURE_TRANSITION, before);

        if (allowed) {
            merchant.changeStatus(to, ATTEMPT);
            assertEquals(to, merchant.getStatus());
            assertEquals(ATTEMPT, merchant.getUpdatedAt());
        } else {
            assertThrows(IllegalStateException.class, () -> merchant.changeStatus(to, ATTEMPT));
            assertEquals(from, merchant.getStatus());
            assertEquals(before, merchant.getUpdatedAt());
        }
        assertEquals(CREATED, merchant.getCreatedAt());
    }

    @Test
    void approvalAndReactivationHaveDifferentPreconditions() {
        Merchant pending = merchantIn(PENDING);
        assertThrows(IllegalStateException.class, () -> pending.reactivate(ATTEMPT));
        assertEquals(PENDING, pending.getStatus());
        assertEquals(CREATED, pending.getUpdatedAt());
        pending.approve(ATTEMPT);
        assertEquals(ACTIVE, pending.getStatus());
        assertEquals(ATTEMPT, pending.getUpdatedAt());

        Merchant suspended = merchantIn(SUSPENDED);
        assertThrows(IllegalStateException.class, () -> suspended.approve(ATTEMPT));
        assertEquals(SUSPENDED, suspended.getStatus());
        assertEquals(FIXTURE_TRANSITION, suspended.getUpdatedAt());
        suspended.reactivate(ATTEMPT);
        assertEquals(ACTIVE, suspended.getStatus());
        assertEquals(ATTEMPT, suspended.getUpdatedAt());
    }

    @Test
    void missingTimestampCannotPartiallyApplyAnOtherwiseLegalTransition() {
        Merchant merchant = merchantIn(PENDING);
        assertThrows(NullPointerException.class, () -> merchant.approve(null));
        assertEquals(PENDING, merchant.getStatus());
        assertEquals(CREATED, merchant.getUpdatedAt());
    }

    private Merchant merchantIn(MerchantStatus status) {
        Merchant merchant = new Merchant("State fixture", "state@example.test", CREATED);
        switch (status) {
            case PENDING -> { }
            case ACTIVE -> merchant.approve(FIXTURE_TRANSITION);
            case SUSPENDED -> {
                merchant.approve(FIXTURE_TRANSITION);
                merchant.changeStatus(SUSPENDED, FIXTURE_TRANSITION);
            }
            case REJECTED -> merchant.changeStatus(REJECTED, FIXTURE_TRANSITION);
        }
        return merchant;
    }
}
