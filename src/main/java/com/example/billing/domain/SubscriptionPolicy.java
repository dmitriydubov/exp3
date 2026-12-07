package com.example.billing.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * Pure domain rules for billing periods, usage quotas, and subscription state transitions.
 */
public final class SubscriptionPolicy {

    private SubscriptionPolicy() {
    }

    public static LocalDate nextPeriodEnd(LocalDate periodStart, BillingCycle cycle) {
        return cycle == BillingCycle.MONTHLY ? periodStart.plusMonths(1) : periodStart.plusYears(1);
    }

    public static boolean isWithinPeriod(Instant timestamp, LocalDate periodStart, LocalDate periodEnd) {
        LocalDate day = timestamp.atOffset(ZoneOffset.UTC).toLocalDate();
        return isDateWithinPeriod(day, periodStart, periodEnd);
    }

    public static boolean isDateWithinPeriod(LocalDate date, LocalDate periodStart, LocalDate periodEnd) {
        return !date.isBefore(periodStart) && date.isBefore(periodEnd);
    }

    public static QuotaSnapshot evaluateQuota(Subscription subscription, Plan plan, long usedUnits) {
        long included = Math.multiplyExact(plan.includedUnits(), subscription.seats());
        long remaining = Math.max(0L, included - usedUnits);
        long overage = Math.max(0L, usedUnits - included);
        Money estimated = plan.overageUnitPrice().multiply(overage);
        return new QuotaSnapshot(
                subscription.id(),
                subscription.periodStart(),
                subscription.periodEnd(),
                included,
                usedUnits,
                remaining,
                overage,
                estimated
        );
    }

    public static Subscription withStatus(Subscription current, SubscriptionStatus nextStatus) {
        return new Subscription(
                current.id(),
                current.accountId(),
                current.planCode(),
                current.seats(),
                nextStatus,
                current.periodStart(),
                current.periodEnd(),
                current.createdAt(),
                current.version() + 1L
        );
    }

    public static Subscription withPlanAndSeats(Subscription current, String nextPlanCode, int nextSeats) {
        return new Subscription(
                current.id(),
                current.accountId(),
                nextPlanCode,
                nextSeats,
                current.status(),
                current.periodStart(),
                current.periodEnd(),
                current.createdAt(),
                current.version() + 1L
        );
    }

    public static Subscription advancePeriod(Subscription current, BillingCycle cycle) {
        LocalDate nextStart = current.periodEnd();
        LocalDate nextEnd = nextPeriodEnd(nextStart, cycle);
        return new Subscription(
                current.id(),
                current.accountId(),
                current.planCode(),
                current.seats(),
                current.status(),
                nextStart,
                nextEnd,
                current.createdAt(),
                current.version() + 1L
        );
    }
}
