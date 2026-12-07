package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Money;
import java.time.Clock;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages customer organizations and their billing suspension status.
 */
public class AccountService {

    private static final String ENTITY_ACCOUNT = "ACCOUNT";

    private final AccountRepository accounts;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public AccountService(AccountRepository accounts, AuditService audit, IdGenerator ids, Clock clock) {
        this.accounts = accounts;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public Account create(CreateAccountCommand cmd) {
        String externalRef = InputValidator.requireExternalRef(cmd.externalRef(), "externalRef");
        String name = InputValidator.requireText(cmd.name(), "name");
        Account account = new Account(ids.nextId(), externalRef, name, AccountStatus.ACTIVE, Money.ZERO, clock.instant());
        if (!accounts.insertIfAbsent(account)) {
            throw BillingException.conflict("DUPLICATE_EXTERNAL_REF", externalRef);
        }
        audit.append(ENTITY_ACCOUNT, account.id(), "ACCOUNT_CREATED", "externalRef=" + externalRef);
        return account;
    }

    public Account getById(String rawId) {
        String id = InputValidator.requireKey(rawId, "accountId");
        return accounts.findById(id).orElseThrow(() -> BillingException.notFound(id));
    }

    @Transactional
    public Account suspend(String rawId) {
        return transitionStatus(rawId, AccountStatus.SUSPENDED, "ACCOUNT_SUSPENDED");
    }

    @Transactional
    public Account activate(String rawId) {
        return transitionStatus(rawId, AccountStatus.ACTIVE, "ACCOUNT_ACTIVATED");
    }

    private Account transitionStatus(String rawId, AccountStatus target, String eventType) {
        String id = InputValidator.requireKey(rawId, "accountId");
        Account current = accounts.findByIdForUpdate(id).orElseThrow(() -> BillingException.notFound(id));
        if (current.status() == target) {
            return current;
        }
        accounts.updateStatus(current.id(), target);
        audit.append(ENTITY_ACCOUNT, current.id(), eventType, "status=" + target.name());
        return new Account(
                current.id(),
                current.externalRef(),
                current.name(),
                target,
                current.creditBalance(),
                current.createdAt()
        );
    }
}
