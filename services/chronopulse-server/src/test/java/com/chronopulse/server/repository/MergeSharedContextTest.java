package com.chronopulse.server.repository;

import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;

/** jsonb_set semantics for the shared context (spec 3.3 B, step 2). */
class MergeSharedContextTest extends IntegrationTest {

    @Test
    void writesEachStepUnderItsOwnKeyAndPreservesNesting() throws Exception {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));

        runRepository.mergeSharedContext(runId, "extract", "{\"records\": [1, 2, 3], \"meta\": {\"source\": \"s3\"}}");
        runRepository.mergeSharedContext(runId, "transform", "{\"count\": 3}");

        JSONAssert.assertEquals("""
                {"extract": {"records": [1, 2, 3], "meta": {"source": "s3"}},
                 "transform": {"count": 3}}
                """, fixtures.sharedContext(runId), true);
    }

    @Test
    void rewritingAStepReplacesOnlyThatKey() throws Exception {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        runRepository.mergeSharedContext(runId, "extract", "{\"records\": 3}");
        runRepository.mergeSharedContext(runId, "transform", "{\"count\": 3}");

        runRepository.mergeSharedContext(runId, "extract", "{\"records\": 5}");

        JSONAssert.assertEquals("{\"extract\": {\"records\": 5}, \"transform\": {\"count\": 3}}",
                fixtures.sharedContext(runId), true);
    }

    @Test
    void stepKeysNeedNoEscapingEvenWithPunctuation() throws Exception {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));

        runRepository.mergeSharedContext(runId, "load.v2-final", "{\"ok\": true}");

        JSONAssert.assertEquals("{\"load.v2-final\": {\"ok\": true}}", fixtures.sharedContext(runId), true);
    }
}
