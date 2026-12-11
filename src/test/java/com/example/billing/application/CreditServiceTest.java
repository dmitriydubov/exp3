package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class CreditServiceTest {

    @Test
    void validatesGrantFieldsInStrictOrderAndChecksAccountExistence() {
        BillingTestFixture fx = new BillingTestFixture();
        Account account = fx.accountService.create(new CreateAccountCommand("org-v", "Val Org"));

        // idempotencyKey takes precedence over amount and reason
        assertValidation(() -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), " ", "0.00", " ")), "idempotencyKey");
        assertValidation(() -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "bad key", "-1.00", null)), "idempotencyKey");
        assertValidation(() -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "k".repeat(65), "10.00", "ok")), "idempotencyKey");

        // amount takes precedence over reason
        assertValidation(() -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "g-1", "0.00", " ")), "amount");
        assertValidation(() -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "g-1", "-5.00", null)), "amount");
        assertValidation(() -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "g-1", "10.125", "ok")), "amount");

        // reason validation
        assertValidation(() -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "g-1", "10.00", "   ")), "reason");
        assertValidation(() -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "g-1", "10.00", "r".repeat(201))), "reason");

        // missing account
        BillingException missing = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand("missing-acc", "g-1", "10.00", "SLA")));
        assertEquals(BillingException.Kind.NOT_FOUND, missing.kind());
        assertEquals("missing-acc", missing.detail());

        BillingException listMissing = assertThrows(BillingException.class, () -> fx.creditService.listByAccount("missing-acc"));
        assertEquals(BillingException.Kind.NOT_FOUND, listMissing.kind());
    }

    @Test
    void grantsCreditsIdempotentlyAndAllowsReplayWhileSuspended() {
        BillingTestFixture fx = new BillingTestFixture();
        Account account = fx.accountService.create(new CreateAccountCommand("org-g", "Grant Org"));
        assertEquals(Money.ZERO, account.creditBalance());

        CreditGrantResult first = fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-1", "50", "  SLA compensation  "));
        assertFalse(first.replayed());
        assertEquals(CreditEntryType.GRANT, first.entry().type());
        assertEquals("50.00", first.entry().amount().toString());
        assertEquals("50.00", first.entry().balanceAfter().toString());
        assertNull(first.entry().referenceId());
        assertEquals("SLA compensation", first.entry().reason());
        assertEquals("50.00", fx.accountService.getById(account.id()).creditBalance().toString());

        // Second distinct grant increases balance to 80.00
        CreditGrantResult second = fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-2", "30.00", "Promo"));
        assertEquals("80.00", second.entry().balanceAfter().toString());

        // Replay of grant-1 returns historical balanceAfter = 50.00 without changing current 80.00 balance
        CreditGrantResult replay = fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-1", "50.00", "SLA compensation"));
        assertTrue(replay.replayed());
        assertEquals(first.entry().id(), replay.entry().id());
        assertEquals("50.00", replay.entry().balanceAfter().toString());
        assertEquals("80.00", fx.accountService.getById(account.id()).creditBalance().toString());

        // Conflicting amount or reason -> 409 IDEMPOTENCY_CONFLICT
        BillingException diffAmount = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-1", "51.00", "SLA compensation")));
        assertEquals(BillingException.Kind.CONFLICT, diffAmount.kind());
        assertEquals("IDEMPOTENCY_CONFLICT", diffAmount.code());
        assertEquals("grant-1", diffAmount.detail());

        BillingException diffReason = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-1", "50.00", "Different reason")));
        assertEquals("IDEMPOTENCY_CONFLICT", diffReason.code());
        assertEquals("grant-1", diffReason.detail());

        // Suspend account: new grant fails 422 ACCOUNT_SUSPENDED, replay still succeeds 200
        Account suspended = fx.accountService.suspend(account.id());
        assertEquals("80.00", suspended.creditBalance().toString());

        BillingException suspendedNew = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-3", "10.00", "Bonus")));
        assertEquals(BillingException.Kind.UNPROCESSABLE, suspendedNew.kind());
        assertEquals("ACCOUNT_SUSPENDED", suspendedNew.code());
        assertEquals(account.id(), suspendedNew.detail());

        CreditGrantResult replayWhileSuspended = fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-1", "50.00", "SLA compensation"));
        assertTrue(replayWhileSuspended.replayed());

        List<CreditEntry> entries = fx.creditService.listByAccount(account.id());
        assertEquals(2, entries.size());
        assertEquals("50.00", entries.get(0).balanceAfter().toString());
        assertEquals("80.00", entries.get(1).balanceAfter().toString());

        List<AuditEvent> accountAudit = fx.auditService.listByEntity("ACCOUNT", account.id());
        assertEquals("ACCOUNT_CREATED", accountAudit.get(0).eventType());
        assertEquals("CREDITS_GRANTED", accountAudit.get(1).eventType());
        assertEquals("CREDITS_GRANTED", accountAudit.get(2).eventType());
        assertEquals("ACCOUNT_SUSPENDED", accountAudit.get(3).eventType());
    }

    @Test
    void handlesGrantInsertRaceGracefully() {
        BillingTestFixture fx = new BillingTestFixture();
        Account account = fx.accountService.create(new CreateAccountCommand("org-race", "Race Org"));

        CreditEntry winner = new CreditEntry(
                "won-credit", account.id(), "k-race", CreditEntryType.GRANT,
                Money.parse("25.00"), Money.parse("25.00"), null, "Comp", Instant.parse("2027-03-10T12:00:00Z"));
        fx.simulateCreditInsertRace(winner);
        CreditGrantResult raced = fx.creditService.grant(new GrantCreditCommand(account.id(), "k-race", "25.00", "Comp"));
        assertTrue(raced.replayed());
        assertEquals("won-credit", raced.entry().id());

        fx.simulateCreditInsertRace(null);
        BillingException missingWinner = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "k-race-2", "25.00", "Comp")));
        assertEquals("IDEMPOTENCY_CONFLICT", missingWinner.code());
    }

    @Test
    void automaticallyAppliesCreditsOnInvoicesAndRestoresOnVoid() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "50.00", 100L, "0.20"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-auto", "Auto Credit Org"));
        fx.creditService.grant(new GrantCreditCommand(account.id(), "g-init", "125.00", "Prepaid balance"));

        // Subscription initial recurring invoice: 2 * 50.00 = 100.00 -> fully covered by credit -> PAID immediately
        SubscriptionCreationResult created = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 2, "2027-03-01"));
        Invoice initial = created.initialInvoice();
        assertEquals("100.00", initial.subtotal().toString());
        assertEquals("100.00", initial.creditApplied().toString());
        assertEquals("0.00", initial.total().toString());
        assertEquals(InvoiceStatus.PAID, initial.status());
        assertEquals(initial.issuedAt(), initial.paidAt());
        assertEquals("25.00", fx.accountService.getById(account.id()).creditBalance().toString());

        // Cannot void auto-PAID invoice
        BillingException voidPaid = assertThrows(BillingException.class, () -> fx.invoiceService.voidInvoice(initial.id()));
        assertEquals("INVOICE_NOT_OPEN", voidPaid.code());
        assertEquals("25.00", fx.accountService.getById(account.id()).creditBalance().toString());

        // Record overage of 50 units -> 50 * 0.20 = 10.00; remaining balance 25.00 covers OVERAGE (10.00 -> PAID)
        // and partially covers RECURRING (15.00 applied -> total 85.00, OPEN)
        fx.usageService.record(new RecordUsageCommand(
                created.subscription().id(), "u-1", "API", 250L, "2027-03-15T10:00:00Z"));
        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        PeriodCloseResult closed = fx.invoiceService.closePeriod(created.subscription().id());

        Invoice overage = closed.overageInvoice().orElseThrow();
        assertEquals("10.00", overage.subtotal().toString());
        assertEquals("10.00", overage.creditApplied().toString());
        assertEquals("0.00", overage.total().toString());
        assertEquals(InvoiceStatus.PAID, overage.status());
        assertEquals(overage.issuedAt(), overage.paidAt());

        Invoice renewal = closed.renewalInvoice();
        assertEquals("100.00", renewal.subtotal().toString());
        assertEquals("15.00", renewal.creditApplied().toString());
        assertEquals("85.00", renewal.total().toString());
        assertEquals(InvoiceStatus.OPEN, renewal.status());
        assertNull(renewal.paidAt());
        assertEquals("0.00", fx.accountService.getById(account.id()).creditBalance().toString());

        // Voiding OPEN renewal invoice restores 15.00 to creditBalance
        Invoice voided = fx.invoiceService.voidInvoice(renewal.id());
        assertEquals(InvoiceStatus.VOID, voided.status());
        assertEquals("15.00", voided.creditApplied().toString());
        assertEquals("15.00", fx.accountService.getById(account.id()).creditBalance().toString());

        List<CreditEntry> ledger = fx.creditService.listByAccount(account.id());
        assertEquals(5, ledger.size());
        assertEquals(CreditEntryType.GRANT, ledger.get(0).type());
        assertEquals("125.00", ledger.get(0).balanceAfter().toString());

        assertEquals(CreditEntryType.INVOICE_APPLIED, ledger.get(1).type());
        assertEquals(initial.id(), ledger.get(1).referenceId());
        assertEquals("Applied to invoice " + initial.id(), ledger.get(1).reason());
        assertEquals("25.00", ledger.get(1).balanceAfter().toString());

        assertEquals(CreditEntryType.INVOICE_APPLIED, ledger.get(2).type());
        assertEquals(overage.id(), ledger.get(2).referenceId());
        assertEquals("15.00", ledger.get(2).balanceAfter().toString());

        assertEquals(CreditEntryType.INVOICE_APPLIED, ledger.get(3).type());
        assertEquals(renewal.id(), ledger.get(3).referenceId());
        assertEquals("0.00", ledger.get(3).balanceAfter().toString());

        assertEquals(CreditEntryType.INVOICE_VOID_RESTORED, ledger.get(4).type());
        assertEquals("15.00", ledger.get(4).amount().toString());
        assertEquals("15.00", ledger.get(4).balanceAfter().toString());
        assertEquals(renewal.id(), ledger.get(4).referenceId());
        assertEquals("Restored from voided invoice " + renewal.id(), ledger.get(4).reason());

        List<String> accountEventTypes = fx.auditService.listByEntity("ACCOUNT", account.id()).stream()
                .map(AuditEvent::eventType)
                .toList();
        assertEquals(
                List.of("ACCOUNT_CREATED", "CREDITS_GRANTED", "CREDITS_APPLIED", "CREDITS_APPLIED", "CREDITS_APPLIED", "CREDITS_RESTORED"),
                accountEventTypes
        );
    }

    private static void assertValidation(Runnable action, String expectedField) {
        BillingException ex = assertThrows(BillingException.class, action::run);
        assertEquals(BillingException.Kind.INVALID, ex.kind());
        assertEquals("VALIDATION", ex.code());
        assertEquals(expectedField, ex.detail());
    }
}
