"""What a task function gets to know about the attempt it is running (Java: TaskContext)."""

from dataclasses import dataclass, field
from typing import Any


class MissingUpstreamError(LookupError):
    """A step asked for the output of a step that has not completed in this run."""


@dataclass(frozen=True)
class TaskContext:
    """One dispatch from the server, as the task function sees it. Created per attempt; only read it.

    Attributes:
        workflow_run_id: the run this attempt belongs to.
        task_id: the task (one step of one run). Retries of the step keep the same task id.
        workflow_name: name of the workflow.
        step_key: which step this is.
        fencing_token: identifies this attempt's lease; useful in an idempotency key for side effects.
        input: the trigger payload for root steps, empty for the others.
        shared: outputs of every step that completed in this run so far, keyed by step key.
    """

    workflow_run_id: str
    task_id: str
    workflow_name: str
    step_key: str
    fencing_token: int
    input: dict[str, Any] = field(default_factory=dict)
    shared: dict[str, Any] = field(default_factory=dict)

    @classmethod
    def from_dispatch(cls, body: dict[str, Any]) -> "TaskContext":
        """Builds the context from a TaskDispatchRequest JSON body (camelCase, as Java sends it)."""
        return cls(
            workflow_run_id=str(body["workflowRunId"]),
            task_id=str(body["taskId"]),
            workflow_name=str(body["workflowName"]),
            step_key=str(body["stepKey"]),
            fencing_token=int(body["fencingToken"]),
            input=dict(body.get("stepInput") or {}),
            shared=dict(body.get("sharedContext") or {}),
        )

    def upstream(self, step_key: str) -> dict[str, Any]:
        """The output of an earlier step of this run.

        Raises:
            MissingUpstreamError: that step has no output in the shared context. Raising fails this
                attempt with a clear message, which is usually what a step that needs it wants.
                Use ``ctx.shared.get(step_key)`` when the output is optional.
        """
        output = self.shared.get(step_key)
        if not isinstance(output, dict):
            raise MissingUpstreamError(
                f"Step '{self.step_key}' needs the output of '{step_key}', which is not in the shared context"
            )
        return output
