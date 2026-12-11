package com.example.billing.config;

import com.example.billing.adapter.persistence.JdbcAccountRepository;
import com.example.billing.adapter.persistence.JdbcAuditEventRepository;
import com.example.billing.adapter.persistence.JdbcCreditEntryRepository;
import com.example.billing.adapter.persistence.JdbcInvoiceRepository;
import com.example.billing.adapter.persistence.JdbcPlanChangeRepository;
import com.example.billing.adapter.persistence.JdbcPlanRepository;
import com.example.billing.adapter.persistence.JdbcSubscriptionRepository;
import com.example.billing.adapter.persistence.JdbcUsageRepository;
import com.example.billing.application.AccountRepository;
import com.example.billing.application.AuditEventRepository;
import com.example.billing.application.CreditEntryRepository;
import com.example.billing.application.IdGenerator;
import com.example.billing.application.InvoiceRepository;
import com.example.billing.application.PlanChangeRepository;
import com.example.billing.application.PlanRepository;
import com.example.billing.application.SubscriptionRepository;
import com.example.billing.application.UsageRepository;
import java.time.Clock;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Wires infrastructure beans: UTC clock, identifier generator, and JDBC repositories.
 */
@Configuration
public class PersistenceConfiguration {

    @Bean
    @ConditionalOnMissingBean(Clock.class)
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConditionalOnMissingBean(IdGenerator.class)
    public IdGenerator idGenerator() {
        return () -> UUID.randomUUID().toString();
    }

    @Bean
    public PlanRepository planRepository(JdbcClient jdbc) {
        return new JdbcPlanRepository(jdbc);
    }

    @Bean
    public AccountRepository accountRepository(JdbcClient jdbc) {
        return new JdbcAccountRepository(jdbc);
    }

    @Bean
    public CreditEntryRepository creditEntryRepository(JdbcClient jdbc) {
        return new JdbcCreditEntryRepository(jdbc);
    }

    @Bean
    public SubscriptionRepository subscriptionRepository(JdbcClient jdbc) {
        return new JdbcSubscriptionRepository(jdbc);
    }

    @Bean
    public PlanChangeRepository planChangeRepository(JdbcClient jdbc) {
        return new JdbcPlanChangeRepository(jdbc);
    }

    @Bean
    public UsageRepository usageRepository(JdbcClient jdbc) {
        return new JdbcUsageRepository(jdbc);
    }

    @Bean
    public InvoiceRepository invoiceRepository(JdbcClient jdbc) {
        return new JdbcInvoiceRepository(jdbc);
    }

    @Bean
    public AuditEventRepository auditEventRepository(JdbcClient jdbc) {
        return new JdbcAuditEventRepository(jdbc);
    }
}
