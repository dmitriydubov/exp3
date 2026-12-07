package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ProrationCalculatorTest {

    private static Plan plan(String code, BillingCycle cycle, String basePrice) {
        return new Plan(code, code, PlanTier.GROWTH, cycle, Money.parse(basePrice), 100L, Money.parse("0.10"), true);
    }

    private static Subscription sub(String planCode, int seats, LocalDate start, LocalDate end) {
        return new Subscription("sub-1", "acc-1", planCode, seats, SubscriptionStatus.ACTIVE,
                start, end, Instant.parse("2027-01-01T00:00:00Z"), 1L);
    }

    @Test
    void roundsUnusedCreditAndProratedChargeSeparatelyWithHalfEven() {
        // 8-day window: 1.00 * 1 / 8 = 0.125 -> 0.12 (HALF_EVEN); 3.00 * 1 / 8 = 0.375 -> 0.38 (HALF_EVEN)
        // Separate rounding gives netAmount = 0.38 - 0.12 = 0.26 (whereas combined (3-1)/8 = 0.25)
        Plan cheap = plan("CHEAP", BillingCycle.MONTHLY, "1.00");
        Plan pricier = plan("PRICIER", BillingCycle.MONTHLY, "3.00");
        Subscription subscription = sub("CHEAP", 1, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 9));

        PlanChangeQuote quote = ProrationCalculator.quote(
                subscription, cheap, pricier, 1, LocalDate.of(2027, 3, 8), Money.ZERO);

        assertEquals(8L, quote.totalDays());
        assertEquals(1L, quote.remainingDays());
        assertEquals("0.12", quote.unusedCredit().toString());
        assertEquals("0.38", quote.proratedCharge().toString());
        assertEquals("0.26", quote.netAmount().toString());
        assertEquals("0.00", quote.creditApplied().toString());
        assertEquals("0.00", quote.creditAdded().toString());
        assertEquals("0.26", quote.amountDue().toString());
    }

    @Test
    void handlesUpgradeWithNoPartialAndFullCredit() {
        Plan starter = plan("STARTER_M", BillingCycle.MONTHLY, "30.00");
        Plan enterprise = plan("ENTERPRISE_M", BillingCycle.MONTHLY, "50.00");
        Subscription subscription = sub("STARTER_M", 2, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 4, 1));
        LocalDate effectiveDate = LocalDate.of(2027, 3, 17);

        // old=60.00 * 15 / 31 = 29.03; new=200.00 * 15 / 31 = 96.77; net=67.74
        PlanChangeQuote partial = ProrationCalculator.quote(
                subscription, starter, enterprise, 4, effectiveDate, Money.parse("20.00"));
        assertEquals(31L, partial.totalDays());
        assertEquals(15L, partial.remainingDays());
        assertEquals("29.03", partial.unusedCredit().toString());
        assertEquals("96.77", partial.proratedCharge().toString());
        assertEquals("67.74", partial.netAmount().toString());
        assertEquals("20.00", partial.creditApplied().toString());
        assertEquals("0.00", partial.creditAdded().toString());
        assertEquals("47.74", partial.amountDue().toString());

        PlanChangeQuote full = ProrationCalculator.quote(
                subscription, starter, enterprise, 4, effectiveDate, Money.parse("100.00"));
        assertEquals("67.74", full.creditApplied().toString());
        assertEquals("0.00", full.creditAdded().toString());
        assertEquals("0.00", full.amountDue().toString());
    }

    @Test
    void handlesDowngradeZeroNetAndAnnualLeapYear() {
        Plan pro = plan("PRO_M", BillingCycle.MONTHLY, "50.00");
        Plan starter = plan("STARTER_M", BillingCycle.MONTHLY, "20.00");
        Plan doublePro = plan("DOUBLE_M", BillingCycle.MONTHLY, "100.00");
        Subscription subscription = sub("PRO_M", 2, LocalDate.of(2027, 4, 1), LocalDate.of(2027, 5, 1));

        // Downgrade mid-month (15/30): old=100 -> 50.00, new=20 -> 10.00, net=-40.00
        PlanChangeQuote downgrade = ProrationCalculator.quote(
                subscription, pro, starter, 1, LocalDate.of(2027, 4, 16), Money.parse("99.00"));
        assertEquals("50.00", downgrade.unusedCredit().toString());
        assertEquals("10.00", downgrade.proratedCharge().toString());
        assertEquals("-40.00", downgrade.netAmount().toString());
        assertEquals("0.00", downgrade.creditApplied().toString());
        assertEquals("40.00", downgrade.creditAdded().toString());
        assertEquals("0.00", downgrade.amountDue().toString());

        // Zero net: 2 * 50.00 -> 1 * 100.00
        PlanChangeQuote zeroNet = ProrationCalculator.quote(
                subscription, pro, doublePro, 1, LocalDate.of(2027, 4, 1), Money.parse("15.00"));
        assertEquals(30L, zeroNet.totalDays());
        assertEquals(30L, zeroNet.remainingDays());
        assertEquals("100.00", zeroNet.unusedCredit().toString());
        assertEquals("100.00", zeroNet.proratedCharge().toString());
        assertEquals("0.00", zeroNet.netAmount().toString());
        assertEquals("0.00", zeroNet.creditApplied().toString());
        assertEquals("0.00", zeroNet.creditAdded().toString());
        assertEquals("0.00", zeroNet.amountDue().toString());

        // Leap year annual period: 2028-01-01 to 2029-01-01 = 366 days
        Plan annualA = plan("ANN_A", BillingCycle.ANNUAL, "366.00");
        Plan annualB = plan("ANN_B", BillingCycle.ANNUAL, "732.00");
        Subscription annualSub = sub("ANN_A", 1, LocalDate.of(2028, 1, 1), LocalDate.of(2029, 1, 1));
        PlanChangeQuote leapQuote = ProrationCalculator.quote(
                annualSub, annualA, annualB, 1, LocalDate.of(2028, 7, 2), Money.ZERO);
        assertEquals(366L, leapQuote.totalDays());
        assertEquals(183L, leapQuote.remainingDays());
        assertEquals("183.00", leapQuote.unusedCredit().toString());
        assertEquals("366.00", leapQuote.proratedCharge().toString());
        assertEquals("183.00", leapQuote.netAmount().toString());
    }
}
