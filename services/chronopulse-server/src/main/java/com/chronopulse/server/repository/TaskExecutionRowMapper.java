package com.chronopulse.server.repository;

import static com.chronopulse.server.repository.JdbcRows.instant;
import static com.chronopulse.server.repository.JdbcRows.stringList;
import static com.chronopulse.server.repository.JdbcRows.uuid;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.jdbc.core.RowMapper;

/**
 * Maps a full {@code task_executions} row. Written by hand because the default mappers cannot read
 * {@code text[]} or {@code jsonb} columns.
 */
final class TaskExecutionRowMapper implements RowMapper<TaskExecution> {

    static final TaskExecutionRowMapper INSTANCE = new TaskExecutionRowMapper();

    @Override
    public TaskExecution mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new TaskExecution(
                uuid(rs, "id"),
                uuid(rs, "workflow_run_id"),
                rs.getString("step_key"),
                ExecutionMode.valueOf(rs.getString("execution_mode")),
                rs.getString("target_endpoint"),
                stringList(rs, "depends_on"),
                rs.getString("input_payload"),
                rs.getString("output_payload"),
                TaskStatus.valueOf(rs.getString("status")),
                rs.getInt("attempt_count"),
                rs.getInt("max_retries"),
                rs.getInt("timeout_ms"),
                instant(rs, "scheduled_at"),
                rs.getString("worker_id"),
                instant(rs, "lease_expires_at"),
                rs.getLong("fencing_token"),
                rs.getString("last_error"),
                rs.getString("last_stack_trace"),
                instant(rs, "started_at"),
                instant(rs, "finished_at"));
    }
}
