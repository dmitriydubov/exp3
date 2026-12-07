package com.example.billing.application;

public record QuotePlanChangeCommand(
        String subscriptionId,
        String targetPlanCode,
        Integer targetSeats,
        String effectiveAt
) {
}
