package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.entity.AuditEvent;

import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.AuditOutcome;

import com.paylite.merchantaccess.filter.CorrelationIdFilter;

import com.paylite.merchantaccess.repository.AuditEventRepository;

import org.slf4j.MDC;

import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.UUID;

@Service
public class AuditService {

    private final AuditEventRepository auditEventRepository;

    private final Clock clock;


    public AuditService(
            AuditEventRepository auditEventRepository,
            Clock clock
    ) {

        this.auditEventRepository =
                auditEventRepository;

        this.clock = clock;
    }


    public void record(

            AuditEventType eventType,

            AuditOutcome outcome,

            UUID actorUserId,

            UUID merchantId,

            String targetType,

            UUID targetId,

            String details

    ) {

        String correlationId =
                MDC.get(
                        CorrelationIdFilter.MDC_KEY
                );

        if (correlationId == null) {

            correlationId =
                    UUID.randomUUID().toString();
        }

        AuditEvent event = new AuditEvent(

                eventType,

                actorUserId,

                merchantId,

                targetType,

                targetId,

                outcome,

                details,

                correlationId,

                clock.instant()
        );

        auditEventRepository.save(event);
    }
}