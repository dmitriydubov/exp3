package com.example.billing.adapter.persistence;

import com.example.billing.application.PlanChangeRepository;
import com.example.billing.domain.Money;
import com.example.billing.domain.PlanChange;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for idempotent mid-period subscription plan changes.
 */
public class JdbcPlanChangeRepository implements PlanChangeRepository {

    private static final String COLUMNS =
            "id, subscription_id, idempotency_key, from_plan_code, to_plan_code, from_seats, to_seats, "
            + "effective_date, period_end, total_days, remaining_days, unused_credit, prorated_charge, "
            + "net_amount, credit_applied, credit_added, amount_due, proration_invoice_id, applied_at";

    private final JdbcClient jdbc;

    public JdbcPlanChangeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<PlanChange> findByIdempotencyKey(String subscriptionId, String idempotencyKey) {
        String sql = "SELECT " + COLUMNS + " FROM plan_changes "
                + "WHERE subscription_id = :subId AND idempotency_key = :key";
        return JdbcRepositorySupport.queryOptional(
                jdbc,
                sql,
                JdbcRepositorySupport.params("subId", subscriptionId, "key", idempotencyKey),
                JdbcPlanChangeRepository::mapPlanChange
        );
    }

    @Override
    public boolean insertIfAbsent(PlanChange change) {
        return JdbcRepositorySupport.tryInsertRow(
                jdbc,
                "plan_changes",
                COLUMNS,
                change.id(),
                change.subscriptionId(),
                change.idempotencyKey(),
                change.fromPlanCode(),
                change.toPlanCode(),
                change.fromSeats(),
                change.toSeats(),
                change.effectiveDate(),
                change.periodEnd(),
                change.totalDays(),
                change.remainingDays(),
                change.unusedCredit().asBigDecimal(),
                change.proratedCharge().asBigDecimal(),
                change.netAmount().asBigDecimal(),
                change.creditApplied().asBigDecimal(),
                change.creditAdded().asBigDecimal(),
                change.amountDue().asBigDecimal(),
                change.prorationInvoiceId(),
                JdbcRepositorySupport.toUtc(change.appliedAt())
        );
    }

    @Override
    public List<PlanChange> findBySubscription(String subscriptionId) {
        String sql = "SELECT " + COLUMNS + " FROM plan_changes WHERE subscription_id = :subId ORDER BY seq ASC";
        return JdbcRepositorySupport.queryList(jdbc, sql, Map.of("subId", subscriptionId), JdbcPlanChangeRepository::mapPlanChange);
    }

    private static PlanChange mapPlanChange(ResultSet rs) throws SQLException {
        return new PlanChange(
                rs.getString("id"),
                rs.getString("subscription_id"),
                rs.getString("idempotency_key"),
                rs.getString("from_plan_code"),
                rs.getString("to_plan_code"),
                rs.getInt("from_seats"),
                rs.getInt("to_seats"),
                rs.getObject("effective_date", LocalDate.class),
                rs.getObject("period_end", LocalDate.class),
                rs.getLong("total_days"),
                rs.getLong("remaining_days"),
                Money.ofDecimal(rs.getBigDecimal("unused_credit")),
                Money.ofDecimal(rs.getBigDecimal("prorated_charge")),
                Money.ofDecimal(rs.getBigDecimal("net_amount")),
                Money.ofDecimal(rs.getBigDecimal("credit_applied")),
                Money.ofDecimal(rs.getBigDecimal("credit_added")),
                Money.ofDecimal(rs.getBigDecimal("amount_due")),
                rs.getString("proration_invoice_id"),
                JdbcRepositorySupport.readInstant(rs, "applied_at")
        );
    }
}
