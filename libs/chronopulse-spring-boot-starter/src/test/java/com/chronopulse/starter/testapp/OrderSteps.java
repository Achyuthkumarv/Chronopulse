package com.chronopulse.starter.testapp;

import com.chronopulse.api.OverlapPolicy;
import com.chronopulse.starter.TaskContext;
import com.chronopulse.starter.annotation.ChronoTask;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;

/** Sample steps covering every supported method shape. */
@Component
public class OrderSteps {

    public record Charge(String chargeId, int amount) {
    }

    public final List<TaskContext> seen = new CopyOnWriteArrayList<>();

    @ChronoTask(workflow = "orders", step = "reserve", cron = "0 0 * * * *", timezone = "Asia/Kolkata")
    Map<String, Object> reserve(TaskContext ctx) {
        seen.add(ctx);
        return Map.of("reserved", ctx.stepInput().getOrDefault("items", 1));
    }

    @ChronoTask(workflow = "orders", step = "charge", dependsOn = "reserve", maxRetries = 5, timeoutMs = 10_000)
    Charge charge(TaskContext ctx) {
        int items = ((Number) ctx.upstream("reserve").orElseThrow().get("reserved")).intValue();
        return new Charge("ch-1", items * 10);
    }

    @ChronoTask(workflow = "orders", step = "notify", dependsOn = "charge", overlap = OverlapPolicy.SKIP)
    void notifyCustomer() {
    }

    @ChronoTask(workflow = "chaos", step = "explode")
    Map<String, Object> explode() {
        throw new IllegalStateException("kaboom");
    }
}
