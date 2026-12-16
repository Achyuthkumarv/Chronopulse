from sqlalchemy import update

from app.db import Incident
from tests.conftest import make_alert


async def test_two_alerts_with_the_same_cause_become_one_incident(incident_service):
    first = await incident_service.record_alert(make_alert(alert_type="FAILURE_RATE_BREACH"))
    second = await incident_service.record_alert(make_alert(alert_type="DEAD_LETTER"))

    assert first.created and first.needs_rca
    assert second.incident_id == first.incident_id
    assert second.matched_by == "fingerprint"
    assert not second.needs_rca, "the analysis is already queued"
    incident = await incident_service.get(first.incident_id)
    assert incident.occurrences == 2
    assert incident.alert_types == {"FAILURE_RATE_BREACH": 1, "DEAD_LETTER": 1}
    assert len(incident.run_ids) == 2


async def test_a_near_duplicate_trace_is_attached_by_similarity(incident_service):
    first = await incident_service.record_alert(make_alert())
    near = make_alert().sample_event.stack_trace.replace(
        "\tat java.base/java.lang.reflect.Method.invoke(Method.java:580)\n",
        "\tat java.base/java.lang.reflect.Method.invoke(Method.java:580)\n\tat com.example.Extra.frame(Extra.java:1)\n",
    )

    second = await incident_service.record_alert(make_alert(trace=near))

    assert second.incident_id == first.incident_id
    assert second.matched_by == "similarity"


async def test_an_unrelated_failure_opens_its_own_incident(incident_service):
    first = await incident_service.record_alert(make_alert())
    other = await incident_service.record_alert(
        make_alert(
            step="parse_prices",
            error="For input string: abc",
            trace='java.lang.NumberFormatException: For input string: "abc"\n'
            "\tat java.base/java.lang.Integer.parseInt(Integer.java:661)\n"
            "\tat com.shop.PriceParser.parse(PriceParser.java:17)",
        )
    )

    assert other.created
    assert other.incident_id != first.incident_id


async def test_resolved_incidents_are_never_reopened(incident_service):
    first = await incident_service.record_alert(make_alert())
    await incident_service.resolve(first.incident_id)

    again = await incident_service.record_alert(make_alert())

    assert again.created
    assert again.incident_id != first.incident_id


async def test_a_redelivered_alert_changes_nothing(incident_service):
    alert = make_alert()
    first = await incident_service.record_alert(alert)

    redelivered = await incident_service.record_alert(alert)

    assert redelivered.incident_id is None
    assert (await incident_service.get(first.incident_id)).occurrences == 1


async def test_analysis_runs_again_after_a_failure_or_when_the_incident_grows(incident_service, settings):
    first = await incident_service.record_alert(make_alert())
    async with incident_service._sessions.begin() as session:
        await session.execute(update(Incident).values(rca_status="FAILED"))

    retry = await incident_service.record_alert(make_alert())
    assert retry.needs_rca, "the last analysis failed"

    async with incident_service._sessions.begin() as session:
        await session.execute(update(Incident).values(rca_status="DONE"))
    outcomes = [await incident_service.record_alert(make_alert()) for _ in range(settings.rerun_rca_at_occurrences - 2)]

    assert [o.needs_rca for o in outcomes][-1] is True, "the tenth occurrence triggers a fresh analysis"
    assert not any(o.needs_rca for o in outcomes[:-1])
    assert (await incident_service.get(first.incident_id)).occurrences == settings.rerun_rca_at_occurrences
