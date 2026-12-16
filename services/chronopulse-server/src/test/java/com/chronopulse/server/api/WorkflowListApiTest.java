package com.chronopulse.server.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.StepSpec;
import com.chronopulse.api.UpdateScheduleRequest;
import com.chronopulse.api.WorkflowDefinitionView;
import com.chronopulse.server.service.WorkflowQueryService;
import com.chronopulse.server.service.WorkflowRegistrationService;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;

/** {@code GET /api/v1/workflows}: the current version of every workflow, for the UI's overview. */
class WorkflowListApiTest extends IntegrationTest {

    @Autowired
    WorkflowRegistrationService registration;

    @Autowired
    WorkflowQueryService workflows;

    @Test
    void listsTheNewestVersionOfEachWorkflowSortedByName() {
        registration.register(Workflows.withCron("report", "0 0 6 * * *"));
        registration.register(Workflows.diamond("etl"));
        registration.register(Workflows.withSteps("etl", List.of(StepSpec.http("extract"), StepSpec.http("load", "extract"))));

        List<WorkflowDefinitionView> list = list();

        assertThat(list).extracting(WorkflowDefinitionView::workflowName).containsExactly("etl", "report");
        assertThat(list).extracting(WorkflowDefinitionView::version).containsExactly(2, 1);
        assertThat(list.getFirst().steps()).extracting(StepSpec::stepKey).containsExactly("extract", "load");
    }

    @Test
    void includesPausedWorkflows() {
        registration.register(Workflows.diamond("etl"));
        workflows.updateSchedule("etl", new UpdateScheduleRequest(null, false));

        assertThat(list()).singleElement().satisfies(w -> assertThat(w.active()).isFalse());
    }

    @Test
    void isEmptyWithoutWorkflows() {
        assertThat(list()).isEmpty();
    }

    private List<WorkflowDefinitionView> list() {
        return http.get().uri("/api/v1/workflows").exchange()
                .expectStatus().isOk()
                .expectBody(new ParameterizedTypeReference<List<WorkflowDefinitionView>>() { })
                .returnResult().getResponseBody();
    }
}
