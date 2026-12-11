package com.example.billing.domain;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Pure domain calculator for mid-period plan and seat change proration quotes.
 */
public final class ProrationCalculator {

    private ProrationCalculator() {
    }

    public static PlanChangeQuote quote(
            Subscription subscription,
            Plan currentPlan,
            Plan targetPlan,
            int targetSeats,
            LocalDate effectiveDate,
            Money availableCredit
    ) {
        long totalDays = ChronoUnit.DAYS.between(subscription.periodStart(), subscription.periodEnd());
        long remainingDays = ChronoUnit.DAYS.between(effectiveDate, subscription.periodEnd());
        Money oldPeriodCost = currentPlan.basePrice().multiply(subscription.seats());
        Money newPeriodCost = targetPlan.basePrice().multiply(targetSeats);
        Money unusedCredit = oldPeriodCost.prorate(remainingDays, totalDays);
        Money proratedCharge = newPeriodCost.prorate(remainingDays, totalDays);
        Money netAmount = proratedCharge.subtract(unusedCredit);

        Money creditApplied;
        Money creditAdded;
        Money amountDue;
        if (netAmount.isPositive()) {
            creditApplied = Money.min(availableCredit, netAmount);
            creditAdded = Money.ZERO;
            amountDue = netAmount.subtract(creditApplied);
        } else if (netAmount.isNegative()) {
            creditApplied = Money.ZERO;
            creditAdded = netAmount.abs();
            amountDue = Money.ZERO;
        } else {
            creditApplied = Money.ZERO;
            creditAdded = Money.ZERO;
            amountDue = Money.ZERO;
        }

        return new PlanChangeQuote(
                subscription.id(),
                currentPlan.code(),
                targetPlan.code(),
                subscription.seats(),
                targetSeats,
                effectiveDate,
                subscription.periodEnd(),
                totalDays,
                remainingDays,
                unusedCredit,
                proratedCharge,
                netAmount,
                creditApplied,
                creditAdded,
                amountDue
        );
    }
}
