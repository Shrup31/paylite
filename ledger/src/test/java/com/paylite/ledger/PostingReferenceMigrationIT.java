package com.paylite.ledger;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.sql.SQLIntegrityConstraintViolationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PostingReferenceMigrationIT {
    @Test
    void upgradePreservesOldTransactionsAndRejectsImpossibleOutcomes() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:upgrade;MODE=PostgreSQL");
             var sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA ledger");
            sql.execute("SET SCHEMA ledger");
            try (var migrations = new Liquibase("db/changelog/db.changelog-master.yaml",
                    new ClassLoaderResourceAccessor(), new JdbcConnection(connection))) {
                migrations.update(6, ""); // through the fingerprint migration
                sql.execute("""
                        INSERT INTO journal_transactions
                        (id, transaction_type, reference_id, currency, total_debit, total_credit, status, created_at)
                        VALUES (random_uuid(), 'CAPTURE', 'old', 'INR', 10, 10, 'POSTED', CURRENT_TIMESTAMP)
                        """);
                sql.execute("""
                        INSERT INTO posting_references (id, reference_id, transaction_id, reference_type, created_at)
                        SELECT random_uuid(), reference_id, id, transaction_type, CURRENT_TIMESTAMP FROM journal_transactions
                        """);
                migrations.update(new Contexts());
                try (var rows = sql.executeQuery("""
                        SELECT r.* FROM posting_references r JOIN journal_transactions t ON t.id = r.transaction_id
                        WHERE r.reference_id = 'old' AND r.failure_code IS NULL AND r.request_fingerprint IS NULL
                        """)) {
                    assertThat(rows.next()).isTrue();
                }
                String insert = """
                        INSERT INTO posting_references
                        (id, reference_id, transaction_id, reference_type, created_at, request_fingerprint, failure_code)
                        VALUES (random_uuid(), 'new', NULL, 'REFUND', CURRENT_TIMESTAMP, REPEAT('a',64), 'INSUFFICIENT_BALANCE')
                        """;
                for (var invalid : new String[]{
                        insert.replace("'INSUFFICIENT_BALANCE'", "NULL"),
                        insert.replace("INSUFFICIENT_BALANCE", "UNKNOWN"),
                        insert.replace("REFUND", "PAYOUT"),
                        insert.replace("REPEAT('a',64)", "NULL"),
                        "UPDATE posting_references SET failure_code='INSUFFICIENT_BALANCE'",
                        "UPDATE posting_references SET transaction_id=random_uuid()"}) {
                    assertThrows(SQLIntegrityConstraintViolationException.class, () -> sql.execute(invalid));
                }
                sql.execute(insert);
                assertThrows(SQLIntegrityConstraintViolationException.class, () -> sql.execute(insert));
            }
        }
    }
}
