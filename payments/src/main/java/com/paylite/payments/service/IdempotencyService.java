
package com.paylite.payments.service;

import com.paylite.payments.entity.IdempotencyKey;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.repository.IdempotencyKeyRepository;

import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository idempotencyKeyRepository;

    public IdempotencyService(
            IdempotencyKeyRepository idempotencyKeyRepository) {

        this.idempotencyKeyRepository = idempotencyKeyRepository;
    }

    public Optional<Payment> findExistingPayment(String key) {

        Optional<IdempotencyKey> existingKey =
                idempotencyKeyRepository.findByKey(key);

        if (existingKey.isPresent()) {
            return Optional.of(existingKey.get().getPayment());
        }

        return Optional.empty();
    }

    public void saveKey(String key, Payment payment) {

        IdempotencyKey keyRecord = new IdempotencyKey();

        keyRecord.setKey(key);
        keyRecord.setPayment(payment);

        idempotencyKeyRepository.save(keyRecord);
    }
}
