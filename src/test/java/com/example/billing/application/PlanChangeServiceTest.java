package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceKind;
import com.example.billing.domain.InvoiceLineType;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.PlanChangeQuote;
import com.example.billing.domain.QuotaSnapshot;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanChangeServiceTest {

    @Test
    void enforcesStrictValidationAndRefusalOrderForQuoteAndApply() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("STARTER_M", "Starter", "STARTER", "MONTHLY", "30.00", 100L, "0.20"));
        fx.planService.create(new CreatePlanCommand("PRO_M", "Pro", "GROWTH", "MONTHLY", "60.00", 500L, "0.10"));
        fx.planService.create(new CreatePlanCommand("ARCHIVED_M", "Archived", "GROWTH", "MONTHLY", "40.00", 200L, "0.10"));
        fx.planService.deactivate("ARCHIVED_M");
        fx.planService.create(new CreatePlanCommand("PRO_Y", "Pro Annual", "GROWTH", "ANNUAL", "600.00", 500L, "0.10"));

        Account account = fx.accountService.create(new CreateAccountCommand("org-ord", "Order Org"));
        SubscriptionCreationResult created = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO_M", 2, "2027-03-01"));
        Subscription sub = created.subscription();
        Invoice openInitial = created.initialInvoice();

        // 1. Field validation order
        assertValidation(() -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), " ", "bad code", 0, "bad")), "idempotencyKey");
        assertValidation(() -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "bad code", 0, "bad")), "targetPlanCode");
        assertValidation(() -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "PRO_M", 0, "bad")), "targetSeats");
        assertValidation(() -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "PRO_M", 10_001, "bad")), "targetSeats");
        assertValidation(() -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "PRO_M", 3, "")), "effectiveAt");
        assertValidation(() -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "PRO_M", 3, "2027-03-17")), "effectiveAt");
        assertValidation(() -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "bad!", 0, "bad")), "targetPlanCode");
        assertValidation(() -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "PRO_M", null, "bad")), "targetSeats");
        assertValidation(() -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "PRO_M", 3, "   ")), "effectiveAt");

        // 2. Missing subscription -> 404
        BillingException missingSub = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand("missing-sub", "UNKNOWN_PLAN", 2, null)));
        assertEquals(BillingException.Kind.NOT_FOUND, missingSub.kind());
        assertEquals("missing-sub", missingSub.detail());

        // 4. Missing target plan beats SUBSCRIPTION_NOT_ACTIVE
        fx.subscriptionService.pause(sub.id());
        BillingException missingPlan = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "no_such_plan", 2, null)));
        assertEquals(BillingException.Kind.NOT_FOUND, missingPlan.kind());
        assertEquals("NO_SUCH_PLAN", missingPlan.detail());

        // 5. SUBSCRIPTION_NOT_ACTIVE beats ACCOUNT_SUSPENDED
        fx.accountService.suspend(account.id());
        BillingException notActive = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "STARTER_M", 1, null)));
        assertEquals("SUBSCRIPTION_NOT_ACTIVE", notActive.code());
        assertEquals("PAUSED", notActive.detail());

        // 6. ACCOUNT_SUSPENDED beats PLAN_INACTIVE
        fx.subscriptionService.resume(sub.id());
        BillingException suspended = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "ARCHIVED_M", 1, null)));
        assertEquals("ACCOUNT_SUSPENDED", suspended.code());
        assertEquals(account.id(), suspended.detail());
        fx.accountService.activate(account.id());

        // 7. PLAN_INACTIVE beats CYCLE_CHANGE_NOT_SUPPORTED
        fx.planService.create(new CreatePlanCommand("OLD_Y", "Old Y", "STARTER", "ANNUAL", "100.00", 10L, "1.00"));
        fx.planService.deactivate("OLD_Y");
        BillingException inactive = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "old_y", 1, null)));
        assertEquals("PLAN_INACTIVE", inactive.code());
        assertEquals("OLD_Y", inactive.detail());

        // 8. CYCLE_CHANGE_NOT_SUPPORTED
        BillingException cycleChange = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "PRO_Y", 2, null)));
        assertEquals("CYCLE_CHANGE_NOT_SUPPORTED", cycleChange.code());
        assertEquals("MONTHLY->ANNUAL", cycleChange.detail());

        // 9. NO_EFFECTIVE_CHANGE beats CHANGE_OUTSIDE_PERIOD
        BillingException noChange = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "pro_m", 2, "2027-05-01T00:00:00Z")));
        assertEquals("NO_EFFECTIVE_CHANGE", noChange.code());
        assertEquals(sub.id(), noChange.detail());

        // 10. CHANGE_OUTSIDE_PERIOD beats UNPAID_INVOICE_EXISTS
        BillingException beforeStart = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "PRO_M", 3, "2027-02-28T23:59:59Z")));
        assertEquals("CHANGE_OUTSIDE_PERIOD", beforeStart.code());
        assertEquals("2027-02-28", beforeStart.detail());

        BillingException atEnd = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "PRO_M", 3, "2027-04-01T00:00:00Z")));
        assertEquals("CHANGE_OUTSIDE_PERIOD", atEnd.code());
        assertEquals("2027-04-01", atEnd.detail());

        // 11. UNPAID_INVOICE_EXISTS beats QUOTA_ALREADY_EXCEEDED
        fx.usageService.record(new RecordUsageCommand(sub.id(), "u-1", "API", 150L, "2027-03-05T10:00:00Z"));
        BillingException unpaid = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "STARTER_M", 1, "2027-03-10T10:00:00Z")));
        assertEquals("UNPAID_INVOICE_EXISTS", unpaid.code());
        assertEquals(openInitial.id(), unpaid.detail());

        // Pay invoice -> now 12. QUOTA_ALREADY_EXCEEDED triggers (used 150 > 100 * 1)
        fx.invoiceService.pay(openInitial.id());
        BillingException quotaExceeded = assertThrows(BillingException.class, () -> fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "STARTER_M", 1, "2027-03-10T10:00:00Z")));
        assertEquals("QUOTA_ALREADY_EXCEEDED", quotaExceeded.code());
        assertEquals("150", quotaExceeded.detail());

        // Exact boundary usedUnits == newIncludedUnits (150 == 150) IS allowed
        fx.planService.create(new CreatePlanCommand("EXACT_M", "Exact", "STARTER", "MONTHLY", "25.00", 150L, "0.20"));
        PlanChangeQuote boundaryQuote = fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "EXACT_M", 1, "2027-03-01T00:00:00Z"));
        assertEquals(LocalDate.of(2027, 3, 1), boundaryQuote.effectiveDate());
        assertEquals(31L, boundaryQuote.remainingDays());
    }

    @Test
    void quotesWithoutMutationAndAppliesUpgradeDowngradeZeroNetAndIdempotentReplay() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("STARTER_M", "Starter", "STARTER", "MONTHLY", "30.00", 100L, "0.20"));
        fx.planService.create(new CreatePlanCommand("ENTERPRISE_M", "Enterprise", "ENTERPRISE", "MONTHLY", "50.00", 500L, "0.10"));
        fx.planService.create(new CreatePlanCommand("SAMECOST_M", "Same Cost", "GROWTH", "MONTHLY", "100.00", 1000L, "0.05"));

        Account account = fx.accountService.create(new CreateAccountCommand("org-chg", "Change Org"));
        fx.creditService.grant(new GrantCreditCommand(account.id(), "g-1", "80.00", "Promo credit"));

        // Create subscription on STARTER_M (2 seats * 30.00 = 60.00 -> fully paid by credit, 20.00 remains)
        SubscriptionCreationResult created = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "STARTER_M", 2, "2027-03-01"));
        Subscription sub = created.subscription();
        assertEquals(InvoiceStatus.PAID, created.initialInvoice().status());
        assertEquals("20.00", fx.accountService.getById(account.id()).creditBalance().toString());

        // Dry-run quote: STARTER_M(2) -> ENTERPRISE_M(4) on 2027-03-17
        PlanChangeQuote quote = fx.planChangeService.quote(
                new QuotePlanChangeCommand(sub.id(), "enterprise_m", 4, "2027-03-17T10:00:00Z"));
        assertEquals("STARTER_M", quote.fromPlanCode());
        assertEquals("ENTERPRISE_M", quote.toPlanCode());
        assertEquals(31L, quote.totalDays());
        assertEquals(15L, quote.remainingDays());
        assertEquals("29.03", quote.unusedCredit().toString());
        assertEquals("96.77", quote.proratedCharge().toString());
        assertEquals("67.74", quote.netAmount().toString());
        assertEquals("20.00", quote.creditApplied().toString());
        assertEquals("0.00", quote.creditAdded().toString());
        assertEquals("47.74", quote.amountDue().toString());

        // Verify dry-run mutated nothing
        assertEquals("STARTER_M", fx.subscriptionService.getById(sub.id()).planCode());
        assertEquals(1L, fx.subscriptionService.getById(sub.id()).version());
        assertEquals("20.00", fx.accountService.getById(account.id()).creditBalance().toString());
        assertEquals(1, fx.invoiceService.listByAccount(account.id()).size());
        assertTrue(fx.planChangeService.listBySubscription(sub.id()).isEmpty());

        // Apply upgrade
        Instant effectiveAt = Instant.parse("2027-03-17T10:00:00Z");
        PlanChangeResult upgradeRes = fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "enterprise_m", 4, effectiveAt.toString()));
        assertFalse(upgradeRes.replayed());
        PlanChange upgrade = upgradeRes.planChange();
        assertNotNull(upgrade.prorationInvoiceId());
        assertEquals("67.74", upgrade.netAmount().toString());
        assertEquals("20.00", upgrade.creditApplied().toString());
        assertEquals("47.74", upgrade.amountDue().toString());
        assertEquals("0.00", fx.accountService.getById(account.id()).creditBalance().toString());

        Subscription afterUpgrade = fx.subscriptionService.getById(sub.id());
        assertEquals("ENTERPRISE_M", afterUpgrade.planCode());
        assertEquals(4, afterUpgrade.seats());
        assertEquals(2L, afterUpgrade.version());
        assertEquals(LocalDate.of(2027, 3, 1), afterUpgrade.periodStart());
        assertEquals(LocalDate.of(2027, 4, 1), afterUpgrade.periodEnd());

        // Inspect PRORATION invoice
        Invoice prorationInv = fx.invoiceService.getById(upgrade.prorationInvoiceId());
        assertEquals(InvoiceKind.PRORATION, prorationInv.kind());
        assertEquals(LocalDate.of(2027, 3, 17), prorationInv.periodStart());
        assertEquals(LocalDate.of(2027, 4, 1), prorationInv.periodEnd());
        assertEquals("67.74", prorationInv.subtotal().toString());
        assertEquals("20.00", prorationInv.creditApplied().toString());
        assertEquals("47.74", prorationInv.total().toString());
        assertEquals(InvoiceStatus.OPEN, prorationInv.status());
        assertNull(prorationInv.paidAt());
        assertEquals(2, prorationInv.lines().size());
        assertEquals(InvoiceLineType.PRORATION_CREDIT, prorationInv.lines().get(0).type());
        assertEquals("-29.03", prorationInv.lines().get(0).amount().toString());
        assertEquals(InvoiceLineType.PRORATION_CHARGE, prorationInv.lines().get(1).type());
        assertEquals("96.77", prorationInv.lines().get(1).amount().toString());

        // Idempotent replay with same date (different time) and with null effectiveAt (even with OPEN invoice!)
        PlanChangeResult replaySameDate = fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "ENTERPRISE_M", 4, "2027-03-17T23:59:59Z"));
        assertTrue(replaySameDate.replayed());
        assertEquals(upgrade.id(), replaySameDate.planChange().id());

        fx.setNow(Instant.parse("2027-06-01T00:00:00Z"));
        PlanChangeResult replayNullDate = fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "ENTERPRISE_M", 4, null));
        assertTrue(replayNullDate.replayed());
        assertEquals(upgrade.id(), replayNullDate.planChange().id());

        // Idempotency conflicts
        BillingException conflictSeats = assertThrows(BillingException.class, () -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "ENTERPRISE_M", 5, null)));
        assertEquals("IDEMPOTENCY_CONFLICT", conflictSeats.code());
        assertEquals("chg-1", conflictSeats.detail());

        BillingException conflictDate = assertThrows(BillingException.class, () -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "ENTERPRISE_M", 4, "2027-03-18T00:00:00Z")));
        assertEquals("IDEMPOTENCY_CONFLICT", conflictDate.code());

        BillingException conflictPlan = assertThrows(BillingException.class, () -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-1", "NON_EXISTENT", 4, null)));
        assertEquals("IDEMPOTENCY_CONFLICT", conflictPlan.code());

        // Pay proration invoice and apply ZERO-NET change: ENTERPRISE_M(4 * 50 = 200) -> SAMECOST_M(2 * 100 = 200)
        fx.invoiceService.pay(prorationInv.id());
        fx.setNow(Instant.parse("2027-03-20T12:00:00Z"));
        PlanChangeResult zeroNetRes = fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-2", "SAMECOST_M", 2, null));
        assertFalse(zeroNetRes.replayed());
        assertNull(zeroNetRes.planChange().prorationInvoiceId());
        assertEquals("0.00", zeroNetRes.planChange().netAmount().toString());
        assertEquals("0.00", zeroNetRes.planChange().creditApplied().toString());
        assertEquals("0.00", zeroNetRes.planChange().creditAdded().toString());
        assertEquals("0.00", zeroNetRes.planChange().amountDue().toString());

        // Apply DOWNGRADE: SAMECOST_M(2 * 100 = 200) -> STARTER_M(1 * 30 = 30) on 2027-03-22 (10/31 days)
        // unusedCredit = 200*10/31 = 64.52; proratedCharge = 30*10/31 = 9.68; net = -54.84; creditAdded = 54.84
        PlanChangeResult downgradeRes = fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-3", "STARTER_M", 1, "2027-03-22T08:00:00Z"));
        assertFalse(downgradeRes.replayed());
        assertNull(downgradeRes.planChange().prorationInvoiceId());
        assertEquals("-54.84", downgradeRes.planChange().netAmount().toString());
        assertEquals("54.84", downgradeRes.planChange().creditAdded().toString());
        assertEquals("0.00", downgradeRes.planChange().amountDue().toString());
        assertEquals("54.84", fx.accountService.getById(account.id()).creditBalance().toString());

        List<CreditEntry> credits = fx.creditService.listByAccount(account.id());
        CreditEntry earned = credits.get(credits.size() - 1);
        assertEquals(CreditEntryType.PLAN_CHANGE_CREDIT, earned.type());
        assertEquals("54.84", earned.amount().toString());
        assertEquals(downgradeRes.planChange().id(), earned.referenceId());
        assertEquals("Proration credit for subscription " + sub.id(), earned.reason());

        // Check quota & close-period use the latest plan (STARTER_M, 1 seat -> 100 included units, $30.00 base)
        fx.usageService.record(new RecordUsageCommand(sub.id(), "u-end", "API", 120L, "2027-03-25T10:00:00Z"));
        QuotaSnapshot quota = fx.usageService.getQuota(sub.id());
        assertEquals(100L, quota.includedUnits());
        assertEquals(20L, quota.overageUnits());
        assertEquals("4.00", quota.estimatedOverage().toString());

        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        PeriodCloseResult closed = fx.invoiceService.closePeriod(sub.id());
        // Credit 54.84 pays OVERAGE (4.00 -> PAID, bal 50.84) and RENEWAL (30.00 -> PAID, bal 20.84)
        assertEquals(InvoiceStatus.PAID, closed.overageInvoice().orElseThrow().status());
        assertEquals("4.00", closed.overageInvoice().get().creditApplied().toString());
        assertEquals(InvoiceStatus.PAID, closed.renewalInvoice().status());
        assertEquals("30.00", closed.renewalInvoice().creditApplied().toString());
        assertEquals("20.84", fx.accountService.getById(account.id()).creditBalance().toString());

        assertEquals(3, fx.planChangeService.listBySubscription(sub.id()).size());
        long planChangedAudits = fx.auditService.listByEntity("SUBSCRIPTION", sub.id()).stream()
                .map(AuditEvent::eventType)
                .filter("SUBSCRIPTION_PLAN_CHANGED"::equals)
                .count();
        assertEquals(3L, planChangedAudits);
    }

    @Test
    void allowsSeatChangeOnArchivedCurrentPlanFullySettledUpgradeAndHandlesOptimisticLockConflict() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("LEGACY_M", "Legacy", "GROWTH", "MONTHLY", "31.00", 100L, "0.10"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-leg", "Legacy Org"));
        fx.creditService.grant(new GrantCreditCommand(account.id(), "g-big", "200.00", "Big credit"));

        SubscriptionCreationResult created = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "LEGACY_M", 1, "2027-03-01"));
        Subscription sub = created.subscription();
        // Deactivate current plan
        fx.planService.deactivate("LEGACY_M");

        // Optimistic lock conflict rolls back cleanly without changing balance or invoices
        fx.setForceSubscriptionUpdateConflict(true);
        BillingException conflict = assertThrows(BillingException.class, () -> fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-seat", "LEGACY_M", 3, "2027-03-17T09:00:00Z")));
        assertEquals("CONCURRENT_MODIFICATION", conflict.code());
        assertTrue(fx.planChangeService.listBySubscription(sub.id()).isEmpty());
        fx.setForceSubscriptionUpdateConflict(false);

        // Seat increase on archived current plan succeeds and proration invoice is auto-PAID with paidAt = effectiveAt
        Instant effectiveAt = Instant.parse("2027-03-17T09:00:00Z");
        PlanChangeResult res = fx.planChangeService.apply(
                new ApplyPlanChangeCommand(sub.id(), "chg-seat", "LEGACY_M", 3, effectiveAt.toString()));
        assertFalse(res.replayed());
        assertEquals("30.00", res.planChange().netAmount().toString());
        assertEquals("30.00", res.planChange().creditApplied().toString());
        assertEquals("0.00", res.planChange().amountDue().toString());

        Invoice proration = fx.invoiceService.getById(res.planChange().prorationInvoiceId());
        assertEquals(InvoiceStatus.PAID, proration.status());
        assertEquals(effectiveAt, proration.issuedAt());
        assertEquals(effectiveAt, proration.paidAt());
        assertEquals("139.00", fx.accountService.getById(account.id()).creditBalance().toString());
    }

    private static void assertValidation(Runnable action, String expectedField) {
        BillingException ex = assertThrows(BillingException.class, action::run);
        assertEquals(BillingException.Kind.INVALID, ex.kind());
        assertEquals("VALIDATION", ex.code());
        assertEquals(expectedField, ex.detail());
    }
}
