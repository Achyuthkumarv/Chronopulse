package com.chronopulse.server.domain;

import java.util.List;

/** A registration or schedule change is well-formed JSON but describes an impossible workflow. */
public class InvalidWorkflowException extends RuntimeException {

    private final List<String> problems;

    public InvalidWorkflowException(List<String> problems) {
        super(problems.size() == 1 ? problems.getFirst() : problems.size() + " problems found");
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
