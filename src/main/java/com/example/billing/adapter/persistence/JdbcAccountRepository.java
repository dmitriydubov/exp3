package com.example.billing.adapter.persistence;

import com.example.billing.application.AccountRepository;
import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Money;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for customer accounts.
 */
public class JdbcAccountRepository implements AccountRepository {

    private static final String COLUMNS = "id, external_ref, name, status, credit_balance, created_at";

    private final JdbcClient jdbc;

    public JdbcAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Account> findById(String id) {
        String sql = "SELECT " + COLUMNS + " FROM accounts WHERE id = :id";
        return JdbcRepositorySupport.queryOptional(jdbc, sql, Map.of("id", id), JdbcAccountRepository::mapAccount);
    }

    @Override
    public Optional<Account> findByIdForUpdate(String id) {
        String sql = "SELECT " + COLUMNS + " FROM accounts WHERE id = :id FOR UPDATE";
        return JdbcRepositorySupport.queryOptional(jdbc, sql, Map.of("id", id), JdbcAccountRepository::mapAccount);
    }

    @Override
    public boolean insertIfAbsent(Account account) {
        return JdbcRepositorySupport.tryInsertRow(
                jdbc,
                "accounts",
                COLUMNS,
                account.id(),
                account.externalRef(),
                account.name(),
                account.status().name(),
                account.creditBalance().asBigDecimal(),
                JdbcRepositorySupport.toUtc(account.createdAt())
        );
    }

    @Override
    public void updateStatus(String id, AccountStatus status) {
        JdbcRepositorySupport.execute(jdbc, "UPDATE accounts SET status = :status WHERE id = :id",
                JdbcRepositorySupport.params("status", status.name(), "id", id));
    }

    @Override
    public void addCredit(String id, Money amount) {
        JdbcRepositorySupport.execute(
                jdbc,
                "UPDATE accounts SET credit_balance = credit_balance + :amount WHERE id = :id",
                JdbcRepositorySupport.params("amount", amount.asBigDecimal(), "id", id)
        );
    }

    @Override
    public boolean deductCredit(String id, Money amount) {
        int updated = JdbcRepositorySupport.execute(
                jdbc,
                "UPDATE accounts SET credit_balance = credit_balance - :amount WHERE id = :id AND credit_balance >= :amount",
                JdbcRepositorySupport.params("amount", amount.asBigDecimal(), "id", id)
        );
        return updated == 1;
    }

    private static Account mapAccount(ResultSet rs) throws SQLException {
        return new Account(
                rs.getString("id"),
                rs.getString("external_ref"),
                rs.getString("name"),
                AccountStatus.valueOf(rs.getString("status")),
                Money.ofDecimal(rs.getBigDecimal("credit_balance")),
                JdbcRepositorySupport.readInstant(rs, "created_at")
        );
    }
}
