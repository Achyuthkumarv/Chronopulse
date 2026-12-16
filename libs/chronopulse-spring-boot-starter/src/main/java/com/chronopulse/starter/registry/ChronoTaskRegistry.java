package com.chronopulse.starter.registry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * Every {@code @ChronoTask} method of the application, grouped by workflow. Filled by
 * {@link ChronoTaskScanner} while beans are created, and checked once all of them exist.
 */
public class ChronoTaskRegistry implements SmartInitializingSingleton {

    private final Map<String, Map<String, TaskHandler>> byWorkflow = new LinkedHashMap<>();

    synchronized void register(TaskHandler handler) {
        String workflow = handler.spec().workflow();
        String step = handler.spec().step();
        TaskHandler existing = byWorkflow.computeIfAbsent(workflow, w -> new LinkedHashMap<>()).putIfAbsent(step, handler);
        if (existing != null) {
            throw new IllegalStateException("@ChronoTask workflow '%s' step '%s' is declared twice: %s and %s"
                    .formatted(workflow, step, existing.describe(), handler.describe()));
        }
    }

    public synchronized Optional<TaskHandler> find(String workflow, String step) {
        return Optional.ofNullable(byWorkflow.getOrDefault(workflow, Map.of()).get(step));
    }

    /** Workflow name to its handlers, sorted by step key so registration content is stable across restarts. */
    public synchronized Map<String, List<TaskHandler>> workflows() {
        Map<String, List<TaskHandler>> copy = new LinkedHashMap<>();
        byWorkflow.forEach((workflow, steps) -> copy.put(workflow, steps.values().stream()
                .sorted(Comparator.comparing(h -> h.spec().step()))
                .toList()));
        return copy;
    }

    /** Declaration mistakes that can only be seen once every bean has been scanned. */
    public synchronized List<String> problems() {
        List<String> problems = new ArrayList<>();
        byWorkflow.forEach((workflow, steps) -> {
            Set<String> crons = new TreeSet<>();
            Set<String> zones = new TreeSet<>();
            steps.values().forEach(h -> {
                if (!h.spec().cron().isBlank()) {
                    crons.add(h.spec().cron().trim());
                }
                if (!h.spec().timezone().isBlank()) {
                    zones.add(h.spec().timezone().trim());
                }
                Arrays.stream(h.spec().dependsOn())
                        .filter(dependency -> !steps.containsKey(dependency))
                        .forEach(dependency -> problems.add("workflow '%s': step '%s' (%s) depends on unknown step '%s'"
                                .formatted(workflow, h.spec().step(), h.describe(), dependency)));
            });
            if (crons.size() > 1) {
                problems.add("workflow '%s': steps declare different crons %s; declare it once".formatted(workflow, crons));
            }
            if (zones.size() > 1) {
                problems.add("workflow '%s': steps declare different timezones %s".formatted(workflow, zones));
            }
        });
        return problems;
    }

    /** Fails application startup on declaration mistakes, before anything is sent to the server. */
    @Override
    public void afterSingletonsInstantiated() {
        List<String> problems = problems();
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Invalid @ChronoTask declarations:\n - " + String.join("\n - ", problems));
        }
    }
}
