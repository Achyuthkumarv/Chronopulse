package com.chronopulse.server.repository;

import static com.chronopulse.server.repository.JdbcRows.instant;
import static com.chronopulse.server.repository.JdbcRows.timestamp;
import static com.chronopulse.server.repository.JdbcRows.uuid;

import com.chronopulse.api.OverlapPolicy;
import com.chronopulse.server.domain.NewDefinition;
import com.chronopulse.server.domain.WorkflowDefinition;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL for {@code workflow_definitions}. Every registration that changes anything adds a version;
 * the highest version of a name is its current definition and the only one that may be active.
 */
@Repository
public class WorkflowDefinitionRepository {

    private static final RowMapper<WorkflowDefinition> ROW_MAPPER = (rs, rowNum) -> new WorkflowDefinition(
            uuid(rs, "id"),
            rs.getString("workflow_name"),
            rs.getInt("version"),
            rs.getString("owner_service"),
            rs.getString("callback_base_url"),
            rs.getString("cron_expression"),
            rs.getString("declared_cron"),
            rs.getBoolean("cron_overridden"),
            rs.getString("timezone"),
            rs.getString("steps_definition"),
            rs.getInt("max_retries"),
            rs.getBoolean("is_active"),
            instant(rs, "next_run_at"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"),
            OverlapPolicy.valueOf(rs.getString("overlap_policy")));

    private final JdbcClient jdbc;

    public WorkflowDefinitionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts one version. Two concurrent registrations of the same new version collide on
     * {@code UNIQUE (workflow_name, version)}; the loser gets a DuplicateKeyException.
     */
    public UUID insert(NewDefinition d) {
        return jdbc.sql("""
                        INSERT INTO workflow_definitions (
                            workflow_name, version, owner_service, callback_base_url, cron_expression,
                            declared_cron, cron_overridden, timezone, steps_definition, max_retries, is_active, next_run_at,
                            overlap_policy)
                        VALUES (
                            :name, :version, :owner, :callback, :cron,
                            :declaredCron, :cronOverridden, :timezone, CAST(:steps AS jsonb), :maxRetries, :active, :nextRunAt,
                            :overlap)
                        RETURNING id
                        """)
                .param("name", d.workflowName())
                .param("version", d.version())
                .param("owner", d.ownerService())
                .param("callback", d.callbackBaseUrl())
                .param("cron", d.cronExpression())
                .param("declaredCron", d.declaredCron())
                .param("cronOverridden", d.cronOverridden())
                .param("timezone", d.timezone())
                .param("steps", d.stepsDefinition())
                .param("maxRetries", d.maxRetries())
                .param("active", d.active())
                .param("nextRunAt", timestamp(d.nextRunAt()))
                .param("overlap", d.overlap().name())
                .query(UUID.class)
                .single();
    }

    public Optional<WorkflowDefinition> findById(UUID id) {
        return jdbc.sql("SELECT * FROM workflow_definitions WHERE id = :id")
                .param("id", id)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * The current version of every workflow, sorted by name. {@code DISTINCT ON} is Postgres's
     * "first row per group": rows are ordered newest version first within each name, and only the
     * first of each name is kept.
     */
    public List<WorkflowDefinition> findAllLatest() {
        return jdbc.sql("""
                        SELECT DISTINCT ON (workflow_name) * FROM workflow_definitions
                        ORDER BY workflow_name, version DESC
                        """)
                .query(ROW_MAPPER)
                .list();
    }

    /** The current (highest) version of a workflow, active or paused. */
    public Optional<WorkflowDefinition> findLatest(String name) {
        return jdbc.sql("""
                        SELECT * FROM workflow_definitions
                        WHERE workflow_name = :name
                        ORDER BY version DESC
                        LIMIT 1
                        """)
                .param("name", name)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * Same as {@link #findLatest} but row-locks the result until the transaction ends. A schedule
     * change made this way waits for (instead of racing) a materializer that is firing the definition.
     */
    public Optional<WorkflowDefinition> findLatestForUpdate(String name) {
        return jdbc.sql("""
                        SELECT * FROM workflow_definitions
                        WHERE workflow_name = :name
                        ORDER BY version DESC
                        LIMIT 1
                        FOR UPDATE
                        """)
                .param("name", name)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * Serializes every write to the definitions of one workflow (registration, schedule change,
     * override removal) until the calling transaction ends. Must be the transaction's first statement
     * on that workflow: under READ COMMITTED each later statement then sees whatever the previous
     * holder committed, including a version it inserted.
     *
     * <p>A row lock cannot do this. A waiting {@code ... ORDER BY version DESC LIMIT 1 FOR UPDATE}
     * re-checks only the row it already found, so it would return a version that was just retired.
     *
     * <p>Key: the two-int form {@code (727002, hashtext(name))}, a key space separate from the
     * outbox publisher's single-bigint {@code 727001}. Two names with the same hash merely wait for
     * each other briefly. The {@code xact} variant is released at commit or rollback, so it cannot leak.
     */
    public void lockWorkflowName(String name) {
        jdbc.sql("SELECT pg_advisory_xact_lock(727002, hashtext(:name))")
                .param("name", name)
                .query((rs, n) -> 1)
                .list();
    }

    /** Retires every version of {@code name} except {@code keepVersion}. */
    public int deactivateOthers(String name, int keepVersion) {
        return jdbc.sql("""
                        UPDATE workflow_definitions
                        SET is_active = FALSE, updated_at = NOW()
                        WHERE workflow_name = :name AND version <> :keep AND is_active
                        """)
                .param("name", name)
                .param("keep", keepVersion)
                .update();
    }

    /**
     * Locks the most overdue active cron definition, skipping rows another transaction already holds
     * and any id in {@code exclude}. The same SKIP LOCKED idea as task leasing, applied to schedules:
     * two server instances never fire the same tick.
     */
    public Optional<WorkflowDefinition> lockNextDue(Collection<UUID> exclude) {
        return jdbc.sql("""
                        SELECT * FROM workflow_definitions
                        WHERE is_active
                          AND next_run_at IS NOT NULL
                          AND next_run_at <= NOW()
                          AND NOT (id = ANY(CAST(:exclude AS uuid[])))
                        ORDER BY next_run_at
                        LIMIT 1
                        FOR UPDATE SKIP LOCKED
                        """)
                .param("exclude", exclude.stream().map(UUID::toString).toArray(String[]::new))
                .query(ROW_MAPPER)
                .optional();
    }

    public int updateNextRunAt(UUID id, Instant nextRunAt) {
        return jdbc.sql("UPDATE workflow_definitions SET next_run_at = :next, updated_at = NOW() WHERE id = :id")
                .param("id", id)
                .param("next", timestamp(nextRunAt))
                .update();
    }

    /** Sets the running cron and whether it overrides the declared one; {@code declared_cron} is never touched here. */
    public int updateSchedule(UUID id, String cronExpression, boolean cronOverridden, boolean active, Instant nextRunAt) {
        return jdbc.sql("""
                        UPDATE workflow_definitions
                        SET cron_expression = :cron, cron_overridden = :overridden, is_active = :active,
                            next_run_at = :next, updated_at = NOW()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("cron", cronExpression)
                .param("overridden", cronOverridden)
                .param("active", active)
                .param("next", timestamp(nextRunAt))
                .update();
    }
}
