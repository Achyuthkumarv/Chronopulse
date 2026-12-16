"""Consumes job.anomaly.alerts. Offsets are committed after each alert is recorded, so a crash
re-delivers at most the alerts in flight, and the incident service ignores those by alert id."""

import asyncio
import logging
from dataclasses import dataclass
from datetime import datetime

from aiokafka import AIOKafkaConsumer

from app.config import Settings
from app.db import utcnow
from app.pipeline import RcaPipeline

log = logging.getLogger(__name__)

RESTART_DELAY_SECONDS = 5


@dataclass
class ConsumerState:
    running: bool = False
    last_message_at: datetime | None = None
    last_error: str | None = None


def _kafka_consumer(settings: Settings) -> AIOKafkaConsumer:
    return AIOKafkaConsumer(
        settings.alerts_topic,
        bootstrap_servers=settings.kafka_bootstrap_servers,
        group_id=settings.consumer_group,
        enable_auto_commit=False,
        auto_offset_reset="earliest",
    )


async def consume_forever(
    settings: Settings, pipeline: RcaPipeline, state: ConsumerState, consumer_factory=_kafka_consumer
) -> None:
    """Keeps a consumer running, restarting it after any failure (Kafka down, a database error).

    `consumer_factory` builds the consumer; tests pass a fake one.
    """
    while True:
        try:
            await _consume(consumer_factory(settings), settings, pipeline, state)
        except asyncio.CancelledError:
            raise
        except Exception as error:
            state.running = False
            state.last_error = str(error)
            log.warning("Alert consumer stopped (%s); restarting in %d s", error, RESTART_DELAY_SECONDS)
            await asyncio.sleep(RESTART_DELAY_SECONDS)


async def _consume(consumer, settings: Settings, pipeline: RcaPipeline, state: ConsumerState) -> None:
    await consumer.start()
    state.running = True
    state.last_error = None
    log.info("Consuming %s as group %s", settings.alerts_topic, settings.consumer_group)
    try:
        async for record in consumer:
            await pipeline.handle_message(record.value)
            await consumer.commit()
            state.last_message_at = utcnow()
    finally:
        state.running = False
        await consumer.stop()
