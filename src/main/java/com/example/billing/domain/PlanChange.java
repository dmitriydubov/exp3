package com.example.billing.domain;

import java.time.Instant;
import java.time.LocalDate;

public record PlanChange(
        String id,
        String subscriptionId,
        String idempotencyKey,
        String fromPlanCode,
        String toPlanCode,
        int fromSeats,
        int toSeats,
        LocalDate effectiveDate,
        LocalDate periodEnd,
        long totalDays,
        long remainingDays,
        Money unusedCredit,
        Money proratedCharge,
        Money netAmount,
        Money creditApplied,
        Money creditAdded,
        Money amountDue,
        String prorationInvoiceId,
        Instant appliedAt
) {
}
