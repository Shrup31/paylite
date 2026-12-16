package com.paylite.ledger.service;

import com.paylite.ledger.config.Money;
import com.paylite.ledger.dto.Responses.PageResponse;
import com.paylite.ledger.dto.Responses.StatementEntryResponse;
import com.paylite.ledger.exception.LedgerException;
import com.paylite.ledger.repository.JournalEntryRepository;
import com.paylite.ledger.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class StatementService {
    private static final Set<String> ALLOWED_SORT_FIELDS = Set.of("createdAt", "amount", "entryType", "currency", "id");

    private final JournalEntryRepository entries;
    private final AccountService accounts;

    @Transactional(readOnly = true)
    public PageResponse<StatementEntryResponse> statement(UUID id, LocalDate from, LocalDate to, Pageable p, CurrentUser u) {
        accounts.getForUser(id, u);
        p.getSort().forEach(order -> {
            if (!ALLOWED_SORT_FIELDS.contains(order.getProperty())) {
                throw new LedgerException(HttpStatus.BAD_REQUEST, "INVALID_SORT", "Invalid sort field");
            }
        });
        if (from != null && to != null && from.isAfter(to))
            throw new LedgerException(HttpStatus.BAD_REQUEST, "INVALID_DATE_RANGE", "from must be on or before to");
        if (LocalDate.MAX.equals(from) || LocalDate.MAX.equals(to))
            throw new LedgerException(HttpStatus.BAD_REQUEST, "INVALID_DATE_RANGE", "Date is outside the supported range");
        Instant start = from == null ? Instant.EPOCH : from.atStartOfDay(ZoneOffset.UTC).toInstant(), end = to == null ? Instant.parse("9999-01-01T00:00:00Z") : to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        if (p.getOffset() > Integer.MAX_VALUE) {
            long total = entries.countByAccount_IdAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(id, start, end);
            return PageResponse.of(new PageImpl<>(List.of(), p, total));
        }
        return PageResponse.of(entries.findStatement(id, start, end, p).map(e -> new StatementEntryResponse(e.getId(), e.getTransaction().getId(), e.getTransaction().getTransactionType(), e.getTransaction().getReferenceId(), e.getEntryType(), Money.of(e.getAmount()), e.getCurrency(), e.getCreatedAt())));
    }
}
