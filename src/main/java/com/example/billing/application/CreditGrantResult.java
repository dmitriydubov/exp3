package com.example.billing.application;

import com.example.billing.domain.CreditEntry;

public record CreditGrantResult(
        CreditEntry entry,
        boolean replayed
) {
}
