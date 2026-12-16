from app import normalizer
from tests.conftest import ledger_trace


def test_the_same_failure_with_different_noise_gets_the_same_signature():
    a, b = normalizer.signature(ledger_trace(), None), normalizer.signature(ledger_trace(), None)

    assert a.text == b.text
    assert a.fingerprint == b.fingerprint
    assert "<uuid>" in a.text and "<ts>" in a.text and "$$Lambda<gen>" in a.text
    assert "[<thread>]" in a.text and "@<addr>" in a.text


def test_keeps_what_locates_the_failure():
    text = normalizer.normalize(ledger_trace())

    assert "DemoFailingWorkflow.java:29" in text
    assert "ledger-service:8080" in text
    assert "... 42 more" not in text


def test_reads_the_exception_types():
    sig = normalizer.signature(ledger_trace(), None)

    assert sig.exception_type == "java.lang.IllegalStateException"
    assert sig.root_cause_type == "java.net.ConnectException"


def test_a_different_exception_is_a_different_signature():
    other = ledger_trace().replace("java.lang.IllegalStateException", "java.lang.NullPointerException")

    assert normalizer.signature(other, None).fingerprint != normalizer.signature(ledger_trace(), None).fingerprint


def test_trims_to_fifteen_outer_and_five_cause_frames():
    frames = "\n".join(f"\tat com.example.Deep.level{i}(Deep.java:{i})" for i in range(30))
    cause_frames = "\n".join(f"\tat com.example.Io.read{i}(Io.java:{i})" for i in range(10))
    trace = f"java.lang.RuntimeException: outer\n{frames}\nCaused by: java.io.IOException: inner\n{cause_frames}"

    lines = normalizer.normalize(trace).splitlines()
    cause_at = lines.index("Caused by: java.io.IOException: inner")

    assert sum(1 for line in lines[:cause_at] if line.startswith("at ")) == 15
    assert sum(1 for line in lines[cause_at:] if line.startswith("at ")) == 5


def test_without_a_trace_the_message_is_the_signature():
    first = normalizer.signature(None, "Lease expired: worker host-1 run 1b4e28ba-2fa1-11d2-883f-0016d3cca427")
    second = normalizer.signature(None, "Lease expired: worker host-1 run 9c5b94b1-35ad-49bb-b118-8e8fc24abf80")

    assert first.fingerprint == second.fingerprint
    assert first.exception_type is None


def test_similarity_separates_near_duplicates_from_unrelated_failures():
    base = normalizer.normalize(ledger_trace())
    near = normalizer.normalize(
        ledger_trace().replace(
            "\tat java.base/java.lang.reflect.Method.invoke(Method.java:580)\n",
            "\tat java.base/java.lang.reflect.Method.invoke(Method.java:580)\n\tat com.example.Extra.frame(Extra.java:1)\n",
        )
    )
    unrelated = normalizer.normalize(
        'java.lang.NumberFormatException: For input string: "abc"\n'
        "\tat java.base/java.lang.Integer.parseInt(Integer.java:661)\n"
        "\tat com.shop.PriceParser.parse(PriceParser.java:17)"
    )

    near_score, unrelated_score = normalizer.similarities(base, [near, unrelated])

    assert near_score > 0.85
    assert unrelated_score < 0.3


def test_worker_ids_are_masked_so_one_cause_is_one_incident():
    before = normalizer.signature(None, "Lease expired: worker build-box-7-3fa9c2b1 stopped reporting")
    after_restart = normalizer.signature(None, "Lease expired: worker build-box-7-9d0e11aa stopped reporting")

    assert before.fingerprint == after_restart.fingerprint
    assert before.text == "Lease expired: worker <worker> stopped reporting"
    assert "build-box" not in before.text


def test_ordinary_words_after_worker_are_kept():
    assert normalizer.scrub("the worker thread died") == "the worker thread died"
    assert normalizer.scrub("worker <worker> again") == "worker <worker> again", "scrubbing twice changes nothing"
