package com.example.billing.application;

import com.example.billing.domain.PlanChange;

public record PlanChangeResult(
        PlanChange planChange,
        boolean replayed
) {
}
