package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.InvoiceDraft;
import com.example.billing.domain.Plan;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
import com.example.billing.domain.SubscriptionStatus;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages subscription creation and pause, resume, and cancel transitions.
 */
public class SubscriptionService {

    private static final String ENTITY_SUBSCRIPTION = "SUBSCRIPTION";

    private final SubscriptionRepository subscriptions;
    private final PlanService plans;
    private final InvoiceRepository invoices;
    private final CreditService credits;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public SubscriptionService(
            SubscriptionRepository subscriptions,
            PlanService plans,
            InvoiceRepository invoices,
            CreditService credits,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.subscriptions = subscriptions;
        this.plans = plans;
        this.invoices = invoices;
        this.credits = credits;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public SubscriptionCreationResult create(CreateSubscriptionCommand cmd) {
        Account account = requireActiveAccount(cmd.accountId());
        Plan plan = requireActivePlan(cmd.planCode());
        int seats = ScalarValidator.requireSeats(cmd.seats(), "seats");
        LocalDate startDate = ScalarValidator.requireDate(cmd.startDate(), "startDate");
        ensureNoActiveSubscription(account.id());
        Subscription subscription = buildNewSubscription(account.id(), plan, seats, startDate);
        subscriptions.insert(subscription);
        audit.append(ENTITY_SUBSCRIPTION, subscription.id(), "SUBSCRIPTION_CREATED", "plan=" + plan.code() + ",seats=" + seats);
        Invoice rawInitial = InvoiceCalculator.recurringInvoice(
                new InvoiceDraft(ids.nextId(), subscription, subscription.createdAt()), plan);
        Invoice initial = credits.issueInvoice(rawInitial, invoices);
        return new SubscriptionCreationResult(subscription, initial);
    }

    public Subscription getById(String rawId) {
        String id = InputValidator.requireKey(rawId, "subscriptionId");
        return subscriptions.findById(id).orElseThrow(() -> BillingException.notFound(id));
    }

    @Transactional
    public Subscription pause(String rawId) {
        Subscription current = getById(rawId);
        if (current.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", current.status().name());
        }
        return saveTransition(current, SubscriptionStatus.PAUSED, "SUBSCRIPTION_PAUSED");
    }

    @Transactional
    public Subscription resume(String rawId) {
        Subscription current = getById(rawId);
        if (current.status() != SubscriptionStatus.PAUSED) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_PAUSED", current.status().name());
        }
        return saveTransition(current, SubscriptionStatus.ACTIVE, "SUBSCRIPTION_RESUMED");
    }

    @Transactional
    public Subscription cancel(String rawId) {
        Subscription current = getById(rawId);
        if (current.status() == SubscriptionStatus.CANCELED) {
            throw BillingException.unprocessable("SUBSCRIPTION_ALREADY_CANCELED", current.id());
        }
        return saveTransition(current, SubscriptionStatus.CANCELED, "SUBSCRIPTION_CANCELED");
    }

    private Account requireActiveAccount(String rawAccountId) {
        String accountId = InputValidator.requireKey(rawAccountId, "accountId");
        Account account = credits.lockAccount(accountId);
        if (account.status() != AccountStatus.ACTIVE) {
            throw BillingException.unprocessable("ACCOUNT_SUSPENDED", account.id());
        }
        return account;
    }

    private Plan requireActivePlan(String rawPlanCode) {
        Plan plan = plans.getByCode(rawPlanCode);
        if (!plan.active()) {
            throw BillingException.unprocessable("PLAN_INACTIVE", plan.code());
        }
        return plan;
    }

    private void ensureNoActiveSubscription(String accountId) {
        if (subscriptions.existsNonCanceledByAccount(accountId)) {
            throw BillingException.conflict("ACTIVE_SUBSCRIPTION_EXISTS", accountId);
        }
    }

    private Subscription buildNewSubscription(String accountId, Plan plan, int seats, LocalDate startDate) {
        LocalDate endDate = SubscriptionPolicy.nextPeriodEnd(startDate, plan.cycle());
        return new Subscription(
                ids.nextId(),
                accountId,
                plan.code(),
                seats,
                SubscriptionStatus.ACTIVE,
                startDate,
                endDate,
                clock.instant(),
                1L
        );
    }

    private Subscription saveTransition(Subscription current, SubscriptionStatus nextStatus, String eventType) {
        Subscription updated = SubscriptionPolicy.withStatus(current, nextStatus);
        if (!subscriptions.update(updated, current.version())) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", current.id());
        }
        audit.append(ENTITY_SUBSCRIPTION, current.id(), eventType, "status=" + nextStatus.name());
        return updated;
    }
}
