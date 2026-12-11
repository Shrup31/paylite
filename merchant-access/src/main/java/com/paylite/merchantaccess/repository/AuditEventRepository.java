package com.paylite.merchantaccess.repository;

import com.paylite.merchantaccess.entity.AuditEvent;

import org.springframework.data.repository.Repository;

import java.util.UUID;

public interface AuditEventRepository
        extends Repository<AuditEvent, UUID> {


    <S extends AuditEvent> S save(S event);
}