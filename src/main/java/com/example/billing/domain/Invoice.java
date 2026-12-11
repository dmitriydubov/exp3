package com.example.billing.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record Invoice(
        String id,
        String subscriptionId,
        String accountId,
        InvoiceKind kind,
        LocalDate periodStart,
        LocalDate periodEnd,
        List<InvoiceLine> lines,
        Money subtotal,
        Money creditApplied,
        Money total,
        InvoiceStatus status,
        Instant issuedAt,
        Instant paidAt
) {
}
