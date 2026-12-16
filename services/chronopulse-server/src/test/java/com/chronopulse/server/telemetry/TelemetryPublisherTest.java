package com.chronopulse.server.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.server.support.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;

/** An event exists exactly when the state change it describes committed. */
class TelemetryPublisherTest extends IntegrationTest {

    @Autowired
    TelemetryPublisher telemetry;

    @Autowired
    OutboxRepository outbox;

    @Test
    void refusesToEmitOutsideATransaction() {
        assertThatThrownBy(() -> telemetry.emit(event()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void anEventCommitsAndRollsBackWithItsTransaction() {
        tx.executeWithoutResult(status -> telemetry.emit(event()));
        assertThat(outbox.backlog()).isEqualTo(1);

        tx.executeWithoutResult(status -> {
            telemetry.emit(event());
            status.setRollbackOnly(); // the state change failed
        });
        assertThat(outbox.backlog()).as("the rolled-back event is gone with it").isEqualTo(1);
    }

    private static com.chronopulse.api.TelemetryEvent event() {
        return Events.run(TelemetryEventType.RUN_STARTED, UUID.randomUUID(), "wf", "RUNNING", null);
    }
}
