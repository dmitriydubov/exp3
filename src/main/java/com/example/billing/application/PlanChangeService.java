package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.Plan;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.PlanChangeQuote;
import com.example.billing.domain.ProrationCalculator;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
import com.example.billing.domain.SubscriptionStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Quotes and applies mid-period subscription plan and seat changes with proration.
 */
public class PlanChangeService {

    private static final String ENTITY_SUBSCRIPTION = "SUBSCRIPTION";

    private final PlanChangeRepository planChanges;
    private final SubscriptionRepository subscriptions;
    private final AccountRepository accounts;
    private final PlanRepository plans;
    private final InvoiceRepository invoices;
    private final UsageService usage;
    private final CreditService credits;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public PlanChangeService(
            PlanChangeRepository planChanges,
            SubscriptionRepository subscriptions,
            AccountRepository accounts,
            PlanRepository plans,
            InvoiceRepository invoices,
            UsageService usage,
            CreditService credits,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.planChanges = planChanges;
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.plans = plans;
        this.invoices = invoices;
        this.usage = usage;
        this.credits = credits;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PlanChangeQuote quote(QuotePlanChangeCommand cmd) {
        String targetPlanCode = InputValidator.requireCode(cmd.targetPlanCode(), "targetPlanCode");
        int targetSeats = ScalarValidator.requireSeats(cmd.targetSeats(), "targetSeats");
        Instant now = clock.instant();
        Instant effectiveAt = resolveEffectiveAt(cmd.effectiveAt(), now);
        String subscriptionId = InputValidator.requireKey(cmd.subscriptionId(), "subscriptionId");

        Subscription subscription = subscriptions.findById(subscriptionId)
                .orElseThrow(() -> BillingException.notFound(subscriptionId));
        Plan targetPlan = plans.findByCode(targetPlanCode)
                .orElseThrow(() -> BillingException.notFound(targetPlanCode));
        Account account = accounts.findById(subscription.accountId())
                .orElseThrow(() -> BillingException.notFound(subscription.accountId()));

        return evaluateEligibleChange(subscription, account, targetPlan, targetSeats, effectiveAt).quote();
    }

    @Transactional
    public PlanChangeResult apply(ApplyPlanChangeCommand cmd) {
        String key = InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey");
        String targetPlanCode = InputValidator.requireCode(cmd.targetPlanCode(), "targetPlanCode");
        int targetSeats = ScalarValidator.requireSeats(cmd.targetSeats(), "targetSeats");
        boolean effectiveAtProvided = cmd.effectiveAt() != null;
        Instant now = clock.instant();
        Instant effectiveAt = resolveEffectiveAt(cmd.effectiveAt(), now);
        String subscriptionId = InputValidator.requireKey(cmd.subscriptionId(), "subscriptionId");

        Subscription initialSubscription = subscriptions.findById(subscriptionId)
                .orElseThrow(() -> BillingException.notFound(subscriptionId));
        Account account = credits.lockAccount(initialSubscription.accountId());
        Subscription subscription = subscriptions.findById(initialSubscription.id())
                .orElseThrow(() -> BillingException.notFound(initialSubscription.id()));

        Optional<PlanChange> existing = planChanges.findByIdempotencyKey(subscription.id(), key);
        if (existing.isPresent()) {
            LocalDate requestedDate = effectiveAt.atOffset(ZoneOffset.UTC).toLocalDate();
            return verifyReplay(existing.get(), targetPlanCode, targetSeats, effectiveAtProvided, requestedDate);
        }

        Plan targetPlan = plans.findByCode(targetPlanCode)
                .orElseThrow(() -> BillingException.notFound(targetPlanCode));
        EvaluatedChange evaluated = evaluateEligibleChange(subscription, account, targetPlan, targetSeats, effectiveAt);
        PlanChangeQuote quote = evaluated.quote();

        Subscription updatedSubscription = SubscriptionPolicy.withPlanAndSeats(subscription, targetPlan.code(), targetSeats);
        if (!subscriptions.update(updatedSubscription, subscription.version())) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", subscription.id());
        }

        String changeId = ids.nextId();
        String prorationInvoiceId = null;
        if (quote.netAmount().isPositive()) {
            Invoice rawProration = InvoiceCalculator.prorationInvoice(
                    ids.nextId(),
                    subscription,
                    evaluated.currentPlan(),
                    targetPlan,
                    quote,
                    effectiveAt
            );
            Invoice issued = credits.issueInvoice(rawProration, invoices);
            prorationInvoiceId = issued.id();
        }

        PlanChange change = new PlanChange(
                changeId,
                subscription.id(),
                key,
                quote.fromPlanCode(),
                quote.toPlanCode(),
                quote.fromSeats(),
                quote.toSeats(),
                quote.effectiveDate(),
                quote.periodEnd(),
                quote.totalDays(),
                quote.remainingDays(),
                quote.unusedCredit(),
                quote.proratedCharge(),
                quote.netAmount(),
                quote.creditApplied(),
                quote.creditAdded(),
                quote.amountDue(),
                prorationInvoiceId,
                now
        );
        if (!planChanges.insertIfAbsent(change)) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", key);
        }

        if (quote.netAmount().isNegative()) {
            credits.earnPlanChangeCredit(account.id(), subscription.id(), change.id(), quote.creditAdded());
        }

        audit.append(
                ENTITY_SUBSCRIPTION,
                subscription.id(),
                "SUBSCRIPTION_PLAN_CHANGED",
                "fromPlan=" + quote.fromPlanCode()
                        + ",toPlan=" + quote.toPlanCode()
                        + ",fromSeats=" + quote.fromSeats()
                        + ",toSeats=" + quote.toSeats()
                        + ",netAmount=" + quote.netAmount()
        );
        return new PlanChangeResult(change, false);
    }

    public List<PlanChange> listBySubscription(String rawSubscriptionId) {
        String subscriptionId = InputValidator.requireKey(rawSubscriptionId, "subscriptionId");
        subscriptions.findById(subscriptionId).orElseThrow(() -> BillingException.notFound(subscriptionId));
        return planChanges.findBySubscription(subscriptionId);
    }

    private EvaluatedChange evaluateEligibleChange(
            Subscription subscription,
            Account account,
            Plan targetPlan,
            int targetSeats,
            Instant effectiveAt
    ) {
        if (subscription.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", subscription.status().name());
        }
        if (account.status() != AccountStatus.ACTIVE) {
            throw BillingException.unprocessable("ACCOUNT_SUSPENDED", account.id());
        }
        if (!targetPlan.active() && !targetPlan.code().equals(subscription.planCode())) {
            throw BillingException.unprocessable("PLAN_INACTIVE", targetPlan.code());
        }
        Plan currentPlan = plans.findByCode(subscription.planCode())
                .orElseThrow(() -> BillingException.notFound(subscription.planCode()));
        if (targetPlan.cycle() != currentPlan.cycle()) {
            throw BillingException.unprocessable(
                    "CYCLE_CHANGE_NOT_SUPPORTED",
                    currentPlan.cycle().name() + "->" + targetPlan.cycle().name()
            );
        }
        if (targetPlan.code().equals(subscription.planCode()) && targetSeats == subscription.seats()) {
            throw BillingException.unprocessable("NO_EFFECTIVE_CHANGE", subscription.id());
        }

        LocalDate effectiveDate = effectiveAt.atOffset(ZoneOffset.UTC).toLocalDate();
        if (!SubscriptionPolicy.isDateWithinPeriod(effectiveDate, subscription.periodStart(), subscription.periodEnd())) {
            throw BillingException.unprocessable("CHANGE_OUTSIDE_PERIOD", effectiveDate.toString());
        }

        Optional<Invoice> openInvoice = invoices.findFirstOpenBySubscription(subscription.id());
        if (openInvoice.isPresent()) {
            throw BillingException.unprocessable("UNPAID_INVOICE_EXISTS", openInvoice.get().id());
        }

        long usedUnits = usage.sumUsedUnits(subscription.id(), subscription.periodStart(), subscription.periodEnd());
        long newIncludedUnits = Math.multiplyExact(targetPlan.includedUnits(), targetSeats);
        if (usedUnits > newIncludedUnits) {
            throw BillingException.unprocessable("QUOTA_ALREADY_EXCEEDED", String.valueOf(usedUnits));
        }

        PlanChangeQuote quote = ProrationCalculator.quote(
                subscription,
                currentPlan,
                targetPlan,
                targetSeats,
                effectiveDate,
                account.creditBalance()
        );
        return new EvaluatedChange(currentPlan, quote);
    }

    private static Instant resolveEffectiveAt(String rawEffectiveAt, Instant defaultNow) {
        if (rawEffectiveAt == null) {
            return defaultNow;
        }
        return ScalarValidator.requireInstant(rawEffectiveAt, "effectiveAt");
    }

    private static PlanChangeResult verifyReplay(
            PlanChange existing,
            String targetPlanCode,
            int targetSeats,
            boolean effectiveAtProvided,
            LocalDate requestedDate
    ) {
        boolean matches = existing.toPlanCode().equals(targetPlanCode)
                && existing.toSeats() == targetSeats
                && (!effectiveAtProvided || existing.effectiveDate().equals(requestedDate));
        if (!matches) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new PlanChangeResult(existing, true);
    }

    private record EvaluatedChange(Plan currentPlan, PlanChangeQuote quote) {
    }
}
