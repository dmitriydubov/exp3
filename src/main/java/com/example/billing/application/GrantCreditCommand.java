package com.example.billing.application;

public record GrantCreditCommand(
        String accountId,
        String idempotencyKey,
        String amount,
        String reason
) {
}
