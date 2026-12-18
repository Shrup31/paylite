package com.paylite.invoices.repository;

import com.paylite.invoices.domain.InvoiceEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface InvoiceEventRepository extends JpaRepository<InvoiceEvent, UUID> {

}
