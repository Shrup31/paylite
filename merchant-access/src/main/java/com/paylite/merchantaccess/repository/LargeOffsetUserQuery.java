package com.paylite.merchantaccess.repository;

import com.paylite.merchantaccess.entity.User;
import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Repository
public class LargeOffsetUserQuery {

    private final EntityManager entities;

    public LargeOffsetUserQuery(EntityManager entities) {
        this.entities = entities;
    }

    // JPA setFirstResult accepts an int. H2 accepts a bound long offset directly.
    public List<User> findPage(UUID merchantId, Pageable page) {
        String orderBy = page.getSort().stream().map(LargeOffsetUserQuery::orderBy).collect(Collectors.joining(", "));
        String sql = """
                SELECT u.* FROM {h-schema}users u
                WHERE u.merchant_id = :merchant
                ORDER BY %s
                OFFSET :pageOffset ROWS FETCH NEXT :pageSize ROWS ONLY
                """.formatted(orderBy);
        return entities.unwrap(Session.class).createNativeQuery(sql, User.class)
                .setParameter("merchant", merchantId)
                .setParameter("pageOffset", page.getOffset())
                .setParameter("pageSize", page.getPageSize())
                .getResultList();
    }

    private static String orderBy(Sort.Order order) {
        String column = switch (order.getProperty()) {
            case "id" -> "u.id";
            case "fullName" -> "u.full_name";
            case "email" -> "u.email";
            case "createdAt" -> "u.created_at";
            default -> throw new IllegalArgumentException("Unsupported user sort");
        };
        return column + (order.isAscending() ? " ASC" : " DESC");
    }
}
