package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.InvoiceDraft;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Plan;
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
 * Closes billing periods and settles or voids invoices.
 */
public class InvoiceService {

    private static final String ENTITY_INVOICE = "INVOICE";
    private static final String ENTITY_SUBSCRIPTION = "SUBSCRIPTION";

    private final InvoiceRepository invoices;
    private final SubscriptionRepository subscriptions;
    private final AccountService accounts;
    private final PlanService plans;
    private final UsageService usage;
    private final CreditService credits;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public InvoiceService(
            InvoiceRepository invoices,
            SubscriptionRepository subscriptions,
            AccountService accounts,
            PlanService plans,
            UsageService usage,
            CreditService credits,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.invoices = invoices;
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.plans = plans;
        this.usage = usage;
        this.credits = credits;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public PeriodCloseResult closePeriod(String rawSubscriptionId) {
        Subscription current = loadLockedActiveForClose(rawSubscriptionId);
        Plan plan = plans.getByCode(current.planCode());
        Instant now = clock.instant();
        long used = usage.sumUsedUnits(current.id(), current.periodStart(), current.periodEnd());
        Subscription advanced = SubscriptionPolicy.advancePeriod(current, plan.cycle());
        if (!subscriptions.update(advanced, current.version())) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", current.id());
        }
        Optional<Invoice> overage = issueOverageIfAny(current, plan, used, now);
        Invoice rawRenewal = InvoiceCalculator.recurringInvoice(new InvoiceDraft(ids.nextId(), advanced, now), plan);
        Invoice renewal = credits.issueInvoice(rawRenewal, invoices);
        audit.append(ENTITY_SUBSCRIPTION, advanced.id(), "PERIOD_CLOSED", "nextPeriodStart=" + advanced.periodStart());
        return new PeriodCloseResult(advanced, renewal, overage);
    }

    public Invoice getById(String rawId) {
        String id = InputValidator.requireKey(rawId, "invoiceId");
        return invoices.findById(id).orElseThrow(() -> BillingException.notFound(id));
    }

    public List<Invoice> listByAccount(String rawAccountId) {
        String accountId = accounts.getById(rawAccountId).id();
        return invoices.findByAccount(accountId);
    }

    @Transactional
    public Invoice pay(String rawInvoiceId) {
        Invoice current = requireOpenInvoice(rawInvoiceId);
        Instant now = clock.instant();
        if (!invoices.updateStatusIfOpen(current.id(), InvoiceStatus.PAID, now)) {
            Invoice latest = invoices.findById(current.id()).orElseThrow(() -> BillingException.notFound(current.id()));
            throw BillingException.unprocessable("INVOICE_NOT_OPEN", latest.status().name());
        }
        Invoice paid = InvoiceCalculator.markPaid(current, now);
        audit.append(ENTITY_INVOICE, paid.id(), "INVOICE_PAID", "total=" + paid.total());
        return paid;
    }

    @Transactional
    public Invoice voidInvoice(String rawInvoiceId) {
        Invoice initial = getById(rawInvoiceId);
        credits.lockAccount(initial.accountId());
        Invoice current = invoices.findById(initial.id())
                .orElseThrow(() -> BillingException.notFound(initial.id()));
        if (current.status() != InvoiceStatus.OPEN) {
            throw BillingException.unprocessable("INVOICE_NOT_OPEN", current.status().name());
        }
        if (!invoices.updateStatusIfOpen(current.id(), InvoiceStatus.VOID, null)) {
            Invoice latest = invoices.findById(current.id()).orElseThrow(() -> BillingException.notFound(current.id()));
            throw BillingException.unprocessable("INVOICE_NOT_OPEN", latest.status().name());
        }
        Invoice voided = InvoiceCalculator.markVoid(current);
        credits.restoreVoidedInvoiceCredit(voided);
        audit.append(ENTITY_INVOICE, voided.id(), "INVOICE_VOIDED", "total=" + voided.total());
        return voided;
    }

    private Subscription loadLockedActiveForClose(String rawSubscriptionId) {
        String id = InputValidator.requireKey(rawSubscriptionId, "subscriptionId");
        Subscription initial = subscriptions.findById(id).orElseThrow(() -> BillingException.notFound(id));
        credits.lockAccount(initial.accountId());
        Subscription current = subscriptions.findById(initial.id()).orElseThrow(() -> BillingException.notFound(initial.id()));
        if (current.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", current.status().name());
        }
        LocalDate today = clock.instant().atOffset(ZoneOffset.UTC).toLocalDate();
        if (today.isBefore(current.periodEnd())) {
            throw BillingException.unprocessable("PERIOD_NOT_ENDED", current.periodEnd().toString());
        }
        return current;
    }

    private Optional<Invoice> issueOverageIfAny(Subscription current, Plan plan, long used, Instant now) {
        InvoiceDraft draft = new InvoiceDraft(ids.nextId(), current, now);
        return InvoiceCalculator.overageInvoice(draft, plan, used)
                .map(raw -> credits.issueInvoice(raw, invoices));
    }

    private Invoice requireOpenInvoice(String rawInvoiceId) {
        Invoice current = getById(rawInvoiceId);
        if (current.status() != InvoiceStatus.OPEN) {
            throw BillingException.unprocessable("INVOICE_NOT_OPEN", current.status().name());
        }
        return current;
    }
}
