package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.Money;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages organization credit balances, manual grants, automatic invoice credit application,
 * proration credits, and credit restoration on voided invoices.
 */
public class CreditService {

    private static final String ENTITY_ACCOUNT = "ACCOUNT";
    private static final String ENTITY_INVOICE = "INVOICE";

    private final AccountRepository accounts;
    private final CreditEntryRepository creditEntries;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public CreditService(
            AccountRepository accounts,
            CreditEntryRepository creditEntries,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.accounts = accounts;
        this.creditEntries = creditEntries;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public CreditGrantResult grant(GrantCreditCommand cmd) {
        String key = InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey");
        Money amount = ScalarValidator.requirePositiveMoney(cmd.amount(), "amount");
        String reason = InputValidator.requireText(cmd.reason(), "reason");
        String accountId = InputValidator.requireKey(cmd.accountId(), "accountId");

        Account account = accounts.findByIdForUpdate(accountId)
                .orElseThrow(() -> BillingException.notFound(accountId));
        Optional<CreditEntry> existing = creditEntries.findByIdempotencyKey(account.id(), key);
        if (existing.isPresent()) {
            return verifyGrantReplay(existing.get(), amount, reason);
        }
        if (account.status() != AccountStatus.ACTIVE) {
            throw BillingException.unprocessable("ACCOUNT_SUSPENDED", account.id());
        }

        Money balanceAfter = account.creditBalance().add(amount);
        CreditEntry entry = new CreditEntry(
                ids.nextId(),
                account.id(),
                key,
                CreditEntryType.GRANT,
                amount,
                balanceAfter,
                null,
                reason,
                clock.instant()
        );
        if (!creditEntries.insertIfAbsent(entry)) {
            CreditEntry raced = creditEntries.findByIdempotencyKey(account.id(), key)
                    .orElseThrow(() -> BillingException.conflict("IDEMPOTENCY_CONFLICT", key));
            return verifyGrantReplay(raced, amount, reason);
        }
        accounts.addCredit(account.id(), amount);
        audit.append(ENTITY_ACCOUNT, account.id(), "CREDITS_GRANTED", "amount=" + amount + ",balanceAfter=" + balanceAfter);
        return new CreditGrantResult(entry, false);
    }

    public List<CreditEntry> listByAccount(String rawAccountId) {
        String accountId = InputValidator.requireKey(rawAccountId, "accountId");
        accounts.findById(accountId).orElseThrow(() -> BillingException.notFound(accountId));
        return creditEntries.findByAccount(accountId);
    }

    Account lockAccount(String accountId) {
        return accounts.findByIdForUpdate(accountId)
                .orElseThrow(() -> BillingException.notFound(accountId));
    }

    Invoice issueInvoice(Invoice rawInvoice, InvoiceRepository invoiceRepository) {
        Account account = lockAccount(rawInvoice.accountId());
        Invoice finalized = InvoiceCalculator.applyCredit(rawInvoice, account.creditBalance());
        invoiceRepository.insert(finalized);
        if (finalized.creditApplied().isPositive()) {
            if (!accounts.deductCredit(account.id(), finalized.creditApplied())) {
                throw BillingException.conflict("CONCURRENT_MODIFICATION", account.id());
            }
            Money balanceAfter = account.creditBalance().subtract(finalized.creditApplied());
            CreditEntry entry = new CreditEntry(
                    ids.nextId(),
                    account.id(),
                    null,
                    CreditEntryType.INVOICE_APPLIED,
                    finalized.creditApplied(),
                    balanceAfter,
                    finalized.id(),
                    "Applied to invoice " + finalized.id(),
                    clock.instant()
            );
            creditEntries.insert(entry);
            audit.append(
                    ENTITY_ACCOUNT,
                    account.id(),
                    "CREDITS_APPLIED",
                    "invoiceId=" + finalized.id() + ",amount=" + finalized.creditApplied() + ",balanceAfter=" + balanceAfter
            );
        }
        audit.append(
                ENTITY_INVOICE,
                finalized.id(),
                "INVOICE_ISSUED",
                "kind=" + finalized.kind().name() + ",total=" + finalized.total()
        );
        return finalized;
    }

    void earnPlanChangeCredit(String accountId, String subscriptionId, String planChangeId, Money creditAdded) {
        Account account = lockAccount(accountId);
        Money balanceAfter = account.creditBalance().add(creditAdded);
        accounts.addCredit(account.id(), creditAdded);
        CreditEntry entry = new CreditEntry(
                ids.nextId(),
                account.id(),
                null,
                CreditEntryType.PLAN_CHANGE_CREDIT,
                creditAdded,
                balanceAfter,
                planChangeId,
                "Proration credit for subscription " + subscriptionId,
                clock.instant()
        );
        creditEntries.insert(entry);
        audit.append(
                ENTITY_ACCOUNT,
                account.id(),
                "CREDITS_EARNED",
                "planChangeId=" + planChangeId + ",amount=" + creditAdded + ",balanceAfter=" + balanceAfter
        );
    }

    void restoreVoidedInvoiceCredit(Invoice voidedInvoice) {
        if (!voidedInvoice.creditApplied().isPositive()) {
            return;
        }
        Account account = lockAccount(voidedInvoice.accountId());
        Money restored = voidedInvoice.creditApplied();
        Money balanceAfter = account.creditBalance().add(restored);
        accounts.addCredit(account.id(), restored);
        CreditEntry entry = new CreditEntry(
                ids.nextId(),
                account.id(),
                null,
                CreditEntryType.INVOICE_VOID_RESTORED,
                restored,
                balanceAfter,
                voidedInvoice.id(),
                "Restored from voided invoice " + voidedInvoice.id(),
                clock.instant()
        );
        creditEntries.insert(entry);
        audit.append(
                ENTITY_ACCOUNT,
                account.id(),
                "CREDITS_RESTORED",
                "invoiceId=" + voidedInvoice.id() + ",amount=" + restored + ",balanceAfter=" + balanceAfter
        );
    }

    private static CreditGrantResult verifyGrantReplay(CreditEntry existing, Money amount, String reason) {
        if (!existing.amount().equals(amount) || !existing.reason().equals(reason)) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new CreditGrantResult(existing, true);
    }
}
