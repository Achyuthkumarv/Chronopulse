"""Webhook posts: one when an incident opens, one when its analysis ends, none in between."""

from tests.conftest import make_alert
from tests.test_pipeline import chronopulse_transport, pipeline_for


async def test_posts_on_open_and_on_the_final_status_even_without_claude(incident_service, settings):
    webhook: list = []
    pipeline = pipeline_for(
        incident_service,
        settings,
        None,  # Claude off: the analysis ends as SKIPPED
        chronopulse_transport("x", webhook=webhook),
        "https://hooks.example/T1",
    )

    first = await pipeline.on_alert(make_alert())
    assert len(webhook) == 1, "posted when the incident opened"
    assert webhook[0]["text"].startswith("*ChronoPulse: new incident* `demo-failing/fail_always`")
    assert "Connection refused (ledger-service:8080)" in webhook[0]["text"]

    await pipeline.on_alert(make_alert())
    await pipeline.on_alert(make_alert())
    assert len(webhook) == 1, "further alerts only raise the count"

    await pipeline.analyse(first.incident_id)

    assert len(webhook) == 2
    assert "(3 failures)" in webhook[1]["text"]
    assert "No analysis (SKIPPED): Claude is switched off" in webhook[1]["text"]


async def test_nothing_is_posted_without_a_webhook(incident_service, settings):
    webhook: list = []
    pipeline = pipeline_for(incident_service, settings, None, chronopulse_transport("x", webhook=webhook))

    outcome = await pipeline.on_alert(make_alert())
    await pipeline.analyse(outcome.incident_id)

    assert webhook == []
