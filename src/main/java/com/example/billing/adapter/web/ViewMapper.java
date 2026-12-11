package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.AccountView;
import com.example.billing.adapter.web.ApiViews.CreditEntryView;
import com.example.billing.adapter.web.ApiViews.PlanView;
import com.example.billing.adapter.web.ApiViews.QuotaView;
import com.example.billing.adapter.web.ApiViews.SubscriptionView;
import com.example.billing.adapter.web.ApiViews.UsageView;
import com.example.billing.domain.Account;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.Plan;
import com.example.billing.domain.QuotaSnapshot;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.UsageRecord;

/**
 * Maps catalog, account, credit, subscription, and usage domain objects to HTTP views.
 */
public final class ViewMapper {

    private ViewMapper() {
    }

    public static PlanView toPlanView(Plan plan) {
        return new PlanView(
                plan.code(),
                plan.name(),
                plan.tier().name(),
                plan.cycle().name(),
                plan.basePrice().toString(),
                plan.includedUnits(),
                plan.overageUnitPrice().toString(),
                plan.active()
        );
    }

    public static AccountView toAccountView(Account account) {
        return new AccountView(
                account.id(),
                account.externalRef(),
                account.name(),
                account.status().name(),
                account.creditBalance().toString(),
                account.createdAt().toString()
        );
    }

    public static CreditEntryView toCreditEntryView(CreditEntry entry, boolean replayed) {
        return new CreditEntryView(
                entry.id(),
                entry.accountId(),
                entry.type().name(),
                entry.amount().toString(),
                entry.balanceAfter().toString(),
                entry.referenceId(),
                entry.reason(),
                entry.createdAt().toString(),
                replayed
        );
    }

    public static SubscriptionView toSubscriptionView(Subscription sub) {
        return new SubscriptionView(
                sub.id(),
                sub.accountId(),
                sub.planCode(),
                sub.seats(),
                sub.status().name(),
                sub.periodStart().toString(),
                sub.periodEnd().toString(),
                sub.createdAt().toString()
        );
    }

    public static UsageView toUsageView(UsageRecord record, boolean replayed) {
        return new UsageView(
                record.id(),
                record.subscriptionId(),
                record.idempotencyKey(),
                record.metric(),
                record.units(),
                record.recordedAt().toString(),
                replayed
        );
    }

    public static QuotaView toQuotaView(QuotaSnapshot quota) {
        return new QuotaView(
                quota.subscriptionId(),
                quota.periodStart().toString(),
                quota.periodEnd().toString(),
                quota.includedUnits(),
                quota.usedUnits(),
                quota.remainingUnits(),
                quota.overageUnits(),
                quota.estimatedOverage().toString()
        );
    }
}
