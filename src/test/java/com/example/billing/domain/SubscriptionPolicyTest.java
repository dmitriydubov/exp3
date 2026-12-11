package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class SubscriptionPolicyTest {

    @Test
    void calculatesNextPeriodEndForMonthlyAndAnnualCycles() {
        LocalDate start = LocalDate.of(2027, 1, 31);
        assertEquals(LocalDate.of(2027, 2, 28), SubscriptionPolicy.nextPeriodEnd(start, BillingCycle.MONTHLY));
        assertEquals(LocalDate.of(2028, 1, 31), SubscriptionPolicy.nextPeriodEnd(start, BillingCycle.ANNUAL));
    }

    @Test
    void checksPeriodBoundariesHalfOpenInUtc() {
        LocalDate start = LocalDate.of(2027, 3, 1);
        LocalDate end = LocalDate.of(2027, 4, 1);

        assertFalse(SubscriptionPolicy.isWithinPeriod(Instant.parse("2027-02-28T23:59:59Z"), start, end));
        assertTrue(SubscriptionPolicy.isWithinPeriod(Instant.parse("2027-03-01T00:00:00Z"), start, end));
        assertTrue(SubscriptionPolicy.isWithinPeriod(Instant.parse("2027-03-31T23:59:59Z"), start, end));
        assertFalse(SubscriptionPolicy.isWithinPeriod(Instant.parse("2027-04-01T00:00:00Z"), start, end));
    }

    @Test
    void evaluatesQuotaUnderAtAndAboveIncludedLimit() {
        Plan plan = new Plan(
                "GROWTH",
                "Growth",
                PlanTier.GROWTH,
                BillingCycle.MONTHLY,
                Money.parse("50.00"),
                1000L,
                Money.parse("0.05"),
                true
        );
        Subscription sub = new Subscription(
                "sub-1",
                "acc-1",
                "GROWTH",
                3,
                SubscriptionStatus.ACTIVE,
                LocalDate.of(2027, 3, 1),
                LocalDate.of(2027, 4, 1),
                Instant.parse("2027-03-01T00:00:00Z"),
                1L
        );

        QuotaSnapshot under = SubscriptionPolicy.evaluateQuota(sub, plan, 2400L);
        assertEquals(3000L, under.includedUnits());
        assertEquals(2400L, under.usedUnits());
        assertEquals(600L, under.remainingUnits());
        assertEquals(0L, under.overageUnits());
        assertEquals(Money.ZERO, under.estimatedOverage());

        QuotaSnapshot exact = SubscriptionPolicy.evaluateQuota(sub, plan, 3000L);
        assertEquals(0L, exact.remainingUnits());
        assertEquals(0L, exact.overageUnits());
        assertEquals(Money.ZERO, exact.estimatedOverage());

        QuotaSnapshot over = SubscriptionPolicy.evaluateQuota(sub, plan, 3250L);
        assertEquals(0L, over.remainingUnits());
        assertEquals(250L, over.overageUnits());
        assertEquals(Money.parse("12.50"), over.estimatedOverage());
    }

    @Test
    void transitionsStatusAndAdvancesPeriodIncrementingVersion() {
        Subscription sub = new Subscription(
                "sub-1",
                "acc-1",
                "GROWTH",
                2,
                SubscriptionStatus.ACTIVE,
                LocalDate.of(2027, 3, 1),
                LocalDate.of(2027, 4, 1),
                Instant.parse("2027-03-01T09:00:00Z"),
                4L
        );

        Subscription paused = SubscriptionPolicy.withStatus(sub, SubscriptionStatus.PAUSED);
        assertEquals(SubscriptionStatus.PAUSED, paused.status());
        assertEquals(5L, paused.version());
        assertEquals(sub.id(), paused.id());
        assertEquals(sub.accountId(), paused.accountId());
        assertEquals(sub.planCode(), paused.planCode());
        assertEquals(sub.seats(), paused.seats());
        assertEquals(sub.periodStart(), paused.periodStart());
        assertEquals(sub.periodEnd(), paused.periodEnd());
        assertEquals(sub.createdAt(), paused.createdAt());

        Subscription advanced = SubscriptionPolicy.advancePeriod(sub, BillingCycle.MONTHLY);
        assertEquals(LocalDate.of(2027, 4, 1), advanced.periodStart());
        assertEquals(LocalDate.of(2027, 5, 1), advanced.periodEnd());
        assertEquals(5L, advanced.version());
        assertEquals(sub.status(), advanced.status());

        Subscription changed = SubscriptionPolicy.withPlanAndSeats(sub, "ENTERPRISE", 5);
        assertEquals("ENTERPRISE", changed.planCode());
        assertEquals(5, changed.seats());
        assertEquals(5L, changed.version());
        assertEquals(sub.periodStart(), changed.periodStart());
        assertEquals(sub.periodEnd(), changed.periodEnd());
        assertEquals(sub.status(), changed.status());

        assertFalse(SubscriptionPolicy.isDateWithinPeriod(LocalDate.of(2027, 2, 28), sub.periodStart(), sub.periodEnd()));
        assertTrue(SubscriptionPolicy.isDateWithinPeriod(LocalDate.of(2027, 3, 1), sub.periodStart(), sub.periodEnd()));
        assertTrue(SubscriptionPolicy.isDateWithinPeriod(LocalDate.of(2027, 3, 31), sub.periodStart(), sub.periodEnd()));
        assertFalse(SubscriptionPolicy.isDateWithinPeriod(LocalDate.of(2027, 4, 1), sub.periodStart(), sub.periodEnd()));
    }
}
