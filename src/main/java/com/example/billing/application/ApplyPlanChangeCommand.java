package com.example.billing.application;

public record ApplyPlanChangeCommand(
        String subscriptionId,
        String idempotencyKey,
        String targetPlanCode,
        Integer targetSeats,
        String effectiveAt
) {
}
