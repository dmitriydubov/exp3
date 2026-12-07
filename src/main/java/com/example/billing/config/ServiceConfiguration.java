package com.example.billing.config;

import com.example.billing.application.AccountRepository;
import com.example.billing.application.AccountService;
import com.example.billing.application.AuditEventRepository;
import com.example.billing.application.AuditService;
import com.example.billing.application.CreditEntryRepository;
import com.example.billing.application.CreditService;
import com.example.billing.application.IdGenerator;
import com.example.billing.application.InvoiceRepository;
import com.example.billing.application.InvoiceService;
import com.example.billing.application.PlanChangeRepository;
import com.example.billing.application.PlanChangeService;
import com.example.billing.application.PlanRepository;
import com.example.billing.application.PlanService;
import com.example.billing.application.SubscriptionRepository;
import com.example.billing.application.SubscriptionService;
import com.example.billing.application.UsageRepository;
import com.example.billing.application.UsageService;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires transactional application services over repository ports.
 */
@Configuration
public class ServiceConfiguration {

    private final SubscriptionRepository subscriptions;
    private final InvoiceRepository invoices;
    private final IdGenerator ids;
    private final Clock clock;

    public ServiceConfiguration(
            SubscriptionRepository subscriptions,
            InvoiceRepository invoices,
            IdGenerator ids,
            Clock clock
    ) {
        this.subscriptions = subscriptions;
        this.invoices = invoices;
        this.ids = ids;
        this.clock = clock;
    }

    @Bean
    public AuditService auditService(AuditEventRepository auditEvents) {
        return new AuditService(auditEvents, ids, clock);
    }

    @Bean
    public PlanService planService(PlanRepository plans) {
        return new PlanService(plans);
    }

    @Bean
    public AccountService accountService(AccountRepository accounts, AuditService auditService) {
        return new AccountService(accounts, auditService, ids, clock);
    }

    @Bean
    public CreditService creditService(
            AccountRepository accounts,
            CreditEntryRepository creditEntries,
            AuditService auditService
    ) {
        return new CreditService(accounts, creditEntries, auditService, ids, clock);
    }

    @Bean
    public SubscriptionService subscriptionService(
            PlanService planService,
            CreditService creditService,
            AuditService auditService
    ) {
        return new SubscriptionService(
                subscriptions,
                planService,
                invoices,
                creditService,
                auditService,
                ids,
                clock
        );
    }

    @Bean
    public UsageService usageService(
            UsageRepository usage,
            SubscriptionService subscriptionService,
            PlanService planService
    ) {
        return new UsageService(usage, subscriptionService, planService, ids, clock);
    }

    @Bean
    public InvoiceService invoiceService(
            AccountService accountService,
            PlanService planService,
            UsageService usageService,
            CreditService creditService,
            AuditService auditService
    ) {
        return new InvoiceService(
                invoices,
                subscriptions,
                accountService,
                planService,
                usageService,
                creditService,
                auditService,
                ids,
                clock
        );
    }

    @Bean
    public PlanChangeService planChangeService(
            PlanChangeRepository planChanges,
            AccountRepository accounts,
            PlanRepository plans,
            UsageService usageService,
            CreditService creditService,
            AuditService auditService
    ) {
        return new PlanChangeService(
                planChanges,
                subscriptions,
                accounts,
                plans,
                invoices,
                usageService,
                creditService,
                auditService,
                ids,
                clock
        );
    }
}
