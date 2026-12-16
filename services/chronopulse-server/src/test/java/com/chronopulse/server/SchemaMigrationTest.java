package com.chronopulse.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import com.chronopulse.server.support.IntegrationTest;
import org.junit.jupiter.api.Test;

/** Proves Flyway applied V1 to a real Postgres and that the schema looks like spec section 3.2. */
class SchemaMigrationTest extends IntegrationTest {

    @Test
    void createsExactlyTheExpectedTables() {
        List<String> tables = jdbc.sql("""
                        SELECT table_name FROM information_schema.tables
                        WHERE table_schema = 'public'
                        ORDER BY table_name
                        """)
                .query(String.class)
                .list();

        assertThat(tables).containsExactly(
                "flyway_schema_history", "outbox_events", "task_executions", "workflow_definitions", "workflow_runs");
    }

    @Test
    void appliesEveryMigrationSuccessfullyInOrderStartingAtVersionOne() {
        List<Map<String, Object>> history = jdbc.sql("""
                        SELECT version, success FROM flyway_schema_history
                        WHERE version IS NOT NULL
                        ORDER BY installed_rank
                        """)
                .query()
                .listOfRows();

        assertThat(history).isNotEmpty().allSatisfy(row -> assertThat(row).containsEntry("success", true));
        assertThat(history).extracting(row -> Integer.parseInt((String) row.get("version")))
                .startsWith(1)
                .isSorted();
    }

    @Test
    void pollAndReaperIndexesArePartial() {
        Map<String, String> indexes = jdbc.sql("""
                        SELECT indexname, indexdef FROM pg_indexes
                        WHERE tablename = 'task_executions'
                        """)
                .query((rs, n) -> Map.entry(rs.getString("indexname"), rs.getString("indexdef")))
                .list()
                .stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        assertThat(indexes).containsKeys("idx_task_poll", "idx_task_expired_leases");
        assertThat(indexes.get("idx_task_poll")).contains("WHERE").contains("'PENDING'");
        assertThat(indexes.get("idx_task_expired_leases")).contains("WHERE").contains("'LEASED'");
    }
}
