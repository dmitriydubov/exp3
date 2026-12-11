package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class InvoiceCalculatorTest {

    private static final Plan PLAN = new Plan(
            "PRO",
            "Pro Monthly",
            PlanTier.GROWTH,
            BillingCycle.MONTHLY,
            Money.parse("40.00"),
            500L,
            Money.parse("0.10"),
            true
    );

    private static final Subscription SUB = new Subscription(
            "sub-10",
            "acc-20",
            "PRO",
            3,
            SubscriptionStatus.ACTIVE,
            LocalDate.of(2027, 5, 1),
            LocalDate.of(2027, 6, 1),
            Instant.parse("2027-05-01T00:00:00Z"),
            1L
    );

    @Test
    void buildsRecurringInvoiceFromSeatsAndBasePrice() {
        Instant issuedAt = Instant.parse("2027-05-01T00:00:00Z");
        Invoice invoice = InvoiceCalculator.recurringInvoice(new InvoiceDraft("inv-1", SUB, issuedAt), PLAN);

        assertEquals("inv-1", invoice.id());
        assertEquals("sub-10", invoice.subscriptionId());
        assertEquals("acc-20", invoice.accountId());
        assertEquals(InvoiceKind.RECURRING, invoice.kind());
        assertEquals(LocalDate.of(2027, 5, 1), invoice.periodStart());
        assertEquals(LocalDate.of(2027, 6, 1), invoice.periodEnd());
        assertEquals(Money.parse("120.00"), invoice.subtotal());
        assertEquals(Money.parse("120.00"), invoice.total());
        assertEquals(InvoiceStatus.OPEN, invoice.status());
        assertEquals(issuedAt, invoice.issuedAt());
        assertNull(invoice.paidAt());
        assertEquals(1, invoice.lines().size());
        InvoiceLine line = invoice.lines().get(0);
        assertEquals(InvoiceLineType.BASE_FEE, line.type());
        assertEquals("Base fee for plan PRO", line.description());
        assertEquals(3L, line.quantity());
        assertEquals(Money.parse("40.00"), line.unitPrice());
        assertEquals(Money.parse("120.00"), line.amount());
    }

    @Test
    void buildsOverageInvoiceOnlyWhenUsageExceedsQuota() {
        Instant issuedAt = Instant.parse("2027-06-01T00:00:00Z");
        InvoiceDraft draft = new InvoiceDraft("inv-over", SUB, issuedAt);

        assertTrue(InvoiceCalculator.overageInvoice(draft, PLAN, 1500L).isEmpty());

        Optional<Invoice> overOpt = InvoiceCalculator.overageInvoice(draft, PLAN, 1620L);
        assertTrue(overOpt.isPresent());
        Invoice over = overOpt.get();
        assertEquals(InvoiceKind.OVERAGE, over.kind());
        assertEquals(Money.parse("12.00"), over.subtotal());
        assertEquals(Money.parse("12.00"), over.total());
        InvoiceLine line = over.lines().get(0);
        assertEquals(InvoiceLineType.OVERAGE, line.type());
        assertEquals("Usage overage for plan PRO", line.description());
        assertEquals(120L, line.quantity());
        assertEquals(Money.parse("0.10"), line.unitPrice());
    }

    @Test
    void marksInvoicePaidOrVoidPreservingMetadata() {
        Instant issuedAt = Instant.parse("2027-05-01T00:00:00Z");
        Instant paidAt = Instant.parse("2027-05-02T12:30:00Z");
        Invoice open = InvoiceCalculator.recurringInvoice(new InvoiceDraft("inv-2", SUB, issuedAt), PLAN);

        Invoice paid = InvoiceCalculator.markPaid(open, paidAt);
        assertEquals(InvoiceStatus.PAID, paid.status());
        assertEquals(paidAt, paid.paidAt());
        assertEquals(open.id(), paid.id());
        assertEquals(open.total(), paid.total());

        Invoice voided = InvoiceCalculator.markVoid(open);
        assertEquals(InvoiceStatus.VOID, voided.status());
        assertNull(voided.paidAt());
        assertEquals(open.id(), voided.id());
        assertEquals(Money.ZERO, voided.creditApplied());
    }

    @Test
    void appliesCreditPartiallyOrFullySettlingInvoice() {
        Instant issuedAt = Instant.parse("2027-05-01T00:00:00Z");
        Invoice raw = InvoiceCalculator.recurringInvoice(new InvoiceDraft("inv-3", SUB, issuedAt), PLAN);

        Invoice none = InvoiceCalculator.applyCredit(raw, Money.ZERO);
        assertEquals(Money.ZERO, none.creditApplied());
        assertEquals(Money.parse("120.00"), none.total());
        assertEquals(InvoiceStatus.OPEN, none.status());
        assertNull(none.paidAt());

        Invoice partial = InvoiceCalculator.applyCredit(raw, Money.parse("50.00"));
        assertEquals(Money.parse("50.00"), partial.creditApplied());
        assertEquals(Money.parse("70.00"), partial.total());
        assertEquals(InvoiceStatus.OPEN, partial.status());
        assertNull(partial.paidAt());

        Invoice full = InvoiceCalculator.applyCredit(raw, Money.parse("150.00"));
        assertEquals(Money.parse("120.00"), full.creditApplied());
        assertEquals(Money.ZERO, full.total());
        assertEquals(InvoiceStatus.PAID, full.status());
        assertEquals(issuedAt, full.paidAt());
    }

    @Test
    void buildsProrationInvoiceWithCreditAndChargeLines() {
        Plan enterprise = new Plan(
                "ENT",
                "Enterprise",
                PlanTier.ENTERPRISE,
                BillingCycle.MONTHLY,
                Money.parse("100.00"),
                2000L,
                Money.parse("0.05"),
                true
        );
        LocalDate effectiveDate = LocalDate.of(2027, 5, 16);
        Instant effectiveAt = Instant.parse("2027-05-16T10:00:00Z");
        PlanChangeQuote quote = ProrationCalculator.quote(SUB, PLAN, enterprise, 4, effectiveDate, Money.parse("20.00"));

        Invoice raw = InvoiceCalculator.prorationInvoice("inv-pror", SUB, PLAN, enterprise, quote, effectiveAt);
        assertEquals(InvoiceKind.PRORATION, raw.kind());
        assertEquals(effectiveDate, raw.periodStart());
        assertEquals(SUB.periodEnd(), raw.periodEnd());
        assertEquals(effectiveAt, raw.issuedAt());
        assertEquals(2, raw.lines().size());

        InvoiceLine creditLine = raw.lines().get(0);
        assertEquals(InvoiceLineType.PRORATION_CREDIT, creditLine.type());
        assertEquals("Unused time on plan PRO", creditLine.description());
        assertEquals(16L, creditLine.quantity());
        assertEquals(Money.parse("40.00"), creditLine.unitPrice());
        assertEquals(quote.unusedCredit().negate(), creditLine.amount());

        InvoiceLine chargeLine = raw.lines().get(1);
        assertEquals(InvoiceLineType.PRORATION_CHARGE, chargeLine.type());
        assertEquals("Remaining time on plan ENT", chargeLine.description());
        assertEquals(16L, chargeLine.quantity());
        assertEquals(Money.parse("100.00"), chargeLine.unitPrice());
        assertEquals(quote.proratedCharge(), chargeLine.amount());

        assertEquals(quote.netAmount(), raw.subtotal());

        Invoice settled = InvoiceCalculator.applyCredit(raw, quote.netAmount());
        assertEquals(InvoiceStatus.PAID, settled.status());
        assertEquals(effectiveAt, settled.paidAt());
        assertEquals(Money.ZERO, settled.total());
    }
}
