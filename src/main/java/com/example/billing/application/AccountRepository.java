package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Money;
import java.util.Optional;

public interface AccountRepository {

    Optional<Account> findById(String id);

    Optional<Account> findByIdForUpdate(String id);

    boolean insertIfAbsent(Account account);

    void updateStatus(String id, AccountStatus status);

    void addCredit(String id, Money amount);

    boolean deductCredit(String id, Money amount);
}
