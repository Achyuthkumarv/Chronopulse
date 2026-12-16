package com.chronopulse.server.api;

import com.chronopulse.server.domain.IdempotencyConflictException;
import com.chronopulse.server.domain.InvalidTriggerException;
import com.chronopulse.server.domain.InvalidWorkflowException;
import com.chronopulse.server.domain.RunFinishedException;
import com.chronopulse.server.domain.RunNotFoundException;
import com.chronopulse.server.domain.StaleFencingTokenException;
import com.chronopulse.server.domain.TaskNotFoundException;
import com.chronopulse.server.domain.WorkflowNotFoundException;
import com.chronopulse.server.domain.WorkflowPausedException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Maps exceptions to RFC 9457 problem details. Extending {@link ResponseEntityExceptionHandler}
 * gives Spring MVC's own errors (bad JSON, unknown paths, wrong methods) the same format.
 *
 * <ul>
 *   <li>400: malformed request (bean validation, unreadable JSON)
 *   <li>404: unknown workflow, run or task
 *   <li>409: request conflicts with current state (paused, stale lease, reused key, concurrent write, run already finished)
 *   <li>422: well-formed but describes an impossible workflow or trigger
 *   <li>500: anything else, with a correlation id that also appears in the log
 * </ul>
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(InvalidWorkflowException.class)
    ProblemDetail invalidWorkflow(InvalidWorkflowException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(422), e.getMessage());
        problem.setTitle("Invalid workflow");
        problem.setProperty("problems", e.problems());
        return problem;
    }

    @ExceptionHandler(InvalidTriggerException.class)
    ProblemDetail invalidTrigger(InvalidTriggerException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(422), e.getMessage());
        problem.setTitle("Invalid trigger");
        return problem;
    }

    @ExceptionHandler({WorkflowNotFoundException.class, RunNotFoundException.class, TaskNotFoundException.class})
    ProblemDetail notFound(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler({WorkflowPausedException.class, IdempotencyConflictException.class,
            StaleFencingTokenException.class, RunFinishedException.class})
    ProblemDetail conflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /** Two requests created the same unique row at once; the client can simply retry. */
    @ExceptionHandler(DuplicateKeyException.class)
    ProblemDetail concurrentWrite(DuplicateKeyException e) {
        log.info("Concurrent write rejected by a unique constraint: {}", e.getMostSpecificCause().getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "A concurrent request changed the same resource; retry the request");
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        String correlationId = UUID.randomUUID().toString();
        log.error("Unhandled error [correlationId={}]", correlationId, e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "Unexpected error; quote correlationId " + correlationId + " when reporting it");
        problem.setProperty("correlationId", correlationId);
        return problem;
    }

    /** Adds the individual field errors, which the default problem detail leaves out. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        ProblemDetail problem = ex.getBody();
        problem.setProperty("problems", ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .sorted()
                .toList());
        return handleExceptionInternal(ex, problem, headers, status, request);
    }
}
