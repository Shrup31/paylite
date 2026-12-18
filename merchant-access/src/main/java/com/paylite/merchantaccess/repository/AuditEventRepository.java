package com.paylite.merchantaccess.repository;

import com.paylite.merchantaccess.entity.AuditEvent;
import java.util.UUID;
import org.springframework.data.repository.Repository;

public interface AuditEventRepository
    extends Repository<AuditEvent, UUID> {


  <S extends AuditEvent> S save(S event);
}