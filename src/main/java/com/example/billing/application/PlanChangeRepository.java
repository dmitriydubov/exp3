package com.example.billing.application;

import com.example.billing.domain.PlanChange;
import java.util.List;
import java.util.Optional;

public interface PlanChangeRepository {

    Optional<PlanChange> findByIdempotencyKey(String subscriptionId, String idempotencyKey);

    boolean insertIfAbsent(PlanChange planChange);

    List<PlanChange> findBySubscription(String subscriptionId);
}
