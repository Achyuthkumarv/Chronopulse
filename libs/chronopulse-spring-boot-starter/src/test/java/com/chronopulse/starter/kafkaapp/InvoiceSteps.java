package com.chronopulse.starter.kafkaapp;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.starter.TaskContext;
import com.chronopulse.starter.annotation.ChronoTask;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;

@Component
public class InvoiceSteps {

    /** Order ids rendered so far, so tests can tell whether the method ran. */
    public static final List<Object> RENDERED = new CopyOnWriteArrayList<>();

    @ChronoTask(workflow = "invoices", step = "render", mode = ExecutionMode.KAFKA_COMMAND)
    public Map<String, Object> render(TaskContext ctx) throws InterruptedException {
        Thread.sleep(700); // long enough for a few heartbeats at the test's 200 ms interval
        RENDERED.add(ctx.stepInput().get("orderId"));
        return Map.of("pdf", "invoice-" + ctx.stepInput().get("orderId") + ".pdf");
    }

    @ChronoTask(workflow = "invoices", step = "explode", mode = ExecutionMode.KAFKA_COMMAND)
    public void explode() {
        throw new IllegalStateException("printer on fire");
    }
}
