package com.chronopulse.server.service;

import com.chronopulse.api.StepSpec;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.stereotype.Component;

/**
 * Checks that a list of steps forms a valid DAG. Reports every problem it finds, not just the
 * first, so a client can fix a registration in one round trip.
 */
@Component
public class DagValidator {

    public List<String> validate(List<StepSpec> steps) {
        List<String> problems = new ArrayList<>();
        if (steps == null || steps.isEmpty()) {
            problems.add("steps: at least one step is required");
            return problems;
        }

        Map<String, StepSpec> byKey = new LinkedHashMap<>();
        for (StepSpec step : steps) {
            if (step.stepKey() == null || step.stepKey().isBlank()) {
                problems.add("steps: every step needs a stepKey");
            } else if (byKey.putIfAbsent(step.stepKey(), step) != null) {
                problems.add("steps: duplicate stepKey '%s'".formatted(step.stepKey()));
            }
        }
        for (StepSpec step : byKey.values()) {
            for (String dependency : step.dependsOn()) {
                if (dependency.equals(step.stepKey())) {
                    problems.add("step '%s' depends on itself".formatted(step.stepKey()));
                } else if (!byKey.containsKey(dependency)) {
                    problems.add("step '%s' depends on unknown step '%s'".formatted(step.stepKey(), dependency));
                }
            }
        }
        if (problems.isEmpty()) {
            Set<String> cyclic = stepsOnCycles(byKey);
            if (!cyclic.isEmpty()) {
                problems.add("dependency cycle among steps: " + String.join(", ", cyclic));
            }
        }
        return problems;
    }

    /**
     * Kahn's algorithm run twice. The forward pass peels off steps whose dependencies can all be
     * satisfied; the backward pass, over what is left, peels off steps nothing remaining depends on
     * (steps merely downstream of a cycle). What survives both passes sits on a cycle.
     */
    private static Set<String> stepsOnCycles(Map<String, StepSpec> byKey) {
        Map<String, List<String>> dependents = new HashMap<>();
        byKey.values().forEach(step -> step.dependsOn()
                .forEach(dep -> dependents.computeIfAbsent(dep, k -> new ArrayList<>()).add(step.stepKey())));

        // Forward: remove steps whose dependencies are all removed.
        Map<String, Integer> unresolved = new HashMap<>();
        byKey.values().forEach(step -> unresolved.put(step.stepKey(), step.dependsOn().size()));
        Deque<String> ready = new ArrayDeque<>();
        unresolved.forEach((key, count) -> {
            if (count == 0) {
                ready.add(key);
            }
        });
        Set<String> remaining = new TreeSet<>(byKey.keySet());
        while (!ready.isEmpty()) {
            String key = ready.poll();
            remaining.remove(key);
            for (String dependent : dependents.getOrDefault(key, List.of())) {
                if (unresolved.merge(dependent, -1, Integer::sum) == 0) {
                    ready.add(dependent);
                }
            }
        }

        // Backward over the remainder: remove steps that no remaining step depends on.
        boolean changed = true;
        while (changed) {
            changed = remaining.removeIf(key -> dependents.getOrDefault(key, List.of()).stream()
                    .noneMatch(remaining::contains));
        }
        return remaining;
    }
}
