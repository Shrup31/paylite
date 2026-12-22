package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.entity.Permission;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.RoleType;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
final class BrowserAccessCache {

  private static final int CAPACITY = 2048;

  private final LinkedHashMap<UUID, Entry> entries =
      new LinkedHashMap<>(128, 0.75f, true);

  record Grants(
      UUID userId,
      UUID merchantId,
      RoleType role,
      List<String> permissions
  ) {

    static Grants current(User user) {
      var role = user.getRole();

      return new Grants(
          user.getId(),
          AuthenticationLocks.merchantId(user),
          role.getName(),
          role.getPermissions()
              .stream()
              .map(Permission::getName)
              .sorted()
              .toList()
      );
    }
  }

  record Entry(
      String tokenHash,
      Grants grants,
      String accessToken,
      Instant expiresAt
  ) {

    @Override
    public String toString() {
      return "BrowserAccess[REDACTED]";
    }
  }

  synchronized Entry find(
      UUID sessionId,
      String hash,
      Grants grants,
      Instant now
  ) {

    Entry entry = entries.get(sessionId);

    if (entry == null
        || !entry.tokenHash().equals(hash)
        || !entry.grants().equals(grants)
        || !entry.expiresAt().isAfter(now)) {

      entries.remove(sessionId);
      return null;
    }

    return entry;
  }

  synchronized void put(UUID sessionId, Entry entry) {

    entries.put(sessionId, entry);

    if (entries.size() > CAPACITY) {
      entries.pollFirstEntry();
    }
  }

  synchronized void remove(UUID sessionId) {
    entries.remove(sessionId);
  }
}