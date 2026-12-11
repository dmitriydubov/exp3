package com.example.billing.application;

import com.example.billing.domain.CreditEntry;
import java.util.List;
import java.util.Optional;

public interface CreditEntryRepository {

    Optional<CreditEntry> findByIdempotencyKey(String accountId, String idempotencyKey);

    boolean insertIfAbsent(CreditEntry entry);

    void insert(CreditEntry entry);

    List<CreditEntry> findByAccount(String accountId);
}
