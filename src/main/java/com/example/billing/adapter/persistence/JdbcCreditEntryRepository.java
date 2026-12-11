package com.example.billing.adapter.persistence;

import com.example.billing.application.CreditEntryRepository;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Money;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for append-only account credit ledger entries.
 */
public class JdbcCreditEntryRepository implements CreditEntryRepository {

    private static final String COLUMNS =
            "id, account_id, idempotency_key, entry_type, amount, balance_after, reference_id, reason, created_at";

    private final JdbcClient jdbc;

    public JdbcCreditEntryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<CreditEntry> findByIdempotencyKey(String accountId, String idempotencyKey) {
        String sql = "SELECT " + COLUMNS + " FROM credit_entries "
                + "WHERE account_id = :accountId AND idempotency_key = :key";
        return JdbcRepositorySupport.queryOptional(
                jdbc,
                sql,
                JdbcRepositorySupport.params("accountId", accountId, "key", idempotencyKey),
                JdbcCreditEntryRepository::mapEntry
        );
    }

    @Override
    public boolean insertIfAbsent(CreditEntry entry) {
        return JdbcRepositorySupport.tryInsertRow(
                jdbc,
                "credit_entries",
                COLUMNS,
                entry.id(),
                entry.accountId(),
                entry.idempotencyKey(),
                entry.type().name(),
                entry.amount().asBigDecimal(),
                entry.balanceAfter().asBigDecimal(),
                entry.referenceId(),
                entry.reason(),
                JdbcRepositorySupport.toUtc(entry.createdAt())
        );
    }

    @Override
    public void insert(CreditEntry entry) {
        JdbcRepositorySupport.insertRow(
                jdbc,
                "credit_entries",
                COLUMNS,
                entry.id(),
                entry.accountId(),
                entry.idempotencyKey(),
                entry.type().name(),
                entry.amount().asBigDecimal(),
                entry.balanceAfter().asBigDecimal(),
                entry.referenceId(),
                entry.reason(),
                JdbcRepositorySupport.toUtc(entry.createdAt())
        );
    }

    @Override
    public List<CreditEntry> findByAccount(String accountId) {
        String sql = "SELECT " + COLUMNS + " FROM credit_entries WHERE account_id = :accountId ORDER BY seq ASC";
        return JdbcRepositorySupport.queryList(jdbc, sql, Map.of("accountId", accountId), JdbcCreditEntryRepository::mapEntry);
    }

    private static CreditEntry mapEntry(ResultSet rs) throws SQLException {
        return new CreditEntry(
                rs.getString("id"),
                rs.getString("account_id"),
                rs.getString("idempotency_key"),
                CreditEntryType.valueOf(rs.getString("entry_type")),
                Money.ofDecimal(rs.getBigDecimal("amount")),
                Money.ofDecimal(rs.getBigDecimal("balance_after")),
                rs.getString("reference_id"),
                rs.getString("reason"),
                JdbcRepositorySupport.readInstant(rs, "created_at")
        );
    }
}
