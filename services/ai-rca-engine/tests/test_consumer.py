"""The Kafka consume loop, with a fake consumer: commit after each recorded alert, restart after a failure."""

import asyncio
from types import SimpleNamespace

import pytest

from app import consumer as consumer_module
from app.consumer import ConsumerState, consume_forever


class FakeConsumer:
    """Hands out its records once, then waits like a real consumer with nothing new to read."""

    def __init__(self, records: list[bytes], log: list[str]):
        self._records = records
        self.log = log

    async def start(self):
        self.log.append("start")

    async def stop(self):
        self.log.append("stop")

    async def commit(self):
        self.log.append("commit")

    def __aiter__(self):
        return self._iterate()

    async def _iterate(self):
        for value in self._records:
            yield SimpleNamespace(value=value)
        await asyncio.Event().wait()  # no more messages: block until cancelled


class RecordingPipeline:
    def __init__(self, log: list[str], fail_on: bytes | None = None):
        self.log = log
        self.fail_on = fail_on

    async def handle_message(self, payload: bytes):
        if payload == self.fail_on:
            self.fail_on = None  # fails once, like a database blip
            self.log.append(f"fail {payload.decode()}")
            raise RuntimeError("database is down")
        self.log.append(f"handle {payload.decode()}")


async def run_until(log: list[str], expected_length: int, task: asyncio.Task) -> None:
    for _ in range(200):
        if len(log) >= expected_length:
            break
        await asyncio.sleep(0.01)
    task.cancel()
    with pytest.raises(asyncio.CancelledError):
        await task


async def test_each_alert_is_committed_after_it_is_recorded(settings):
    log: list[str] = []
    state = ConsumerState()
    task = asyncio.create_task(
        consume_forever(settings, RecordingPipeline(log), state, lambda s: FakeConsumer([b"a1", b"a2"], log))
    )

    await run_until(log, 5, task)

    assert log == ["start", "handle a1", "commit", "handle a2", "commit", "stop"]
    assert state.last_message_at is not None
    assert state.running is False, "a stopped consumer is reported as stopped"


async def test_a_failure_restarts_the_consumer_without_committing_the_failed_alert(settings, monkeypatch):
    monkeypatch.setattr(consumer_module, "RESTART_DELAY_SECONDS", 0)
    log: list[str] = []
    state = ConsumerState()
    # Kafka redelivers the uncommitted record to the new consumer: both consumers start at a2.
    task = asyncio.create_task(
        consume_forever(settings, RecordingPipeline(log, fail_on=b"a2"), state, lambda s: FakeConsumer([b"a2"], log))
    )

    await run_until(log, 6, task)

    assert log[:6] == ["start", "fail a2", "stop", "start", "handle a2", "commit"]
    assert state.last_error is None, "cleared once the new consumer started"
