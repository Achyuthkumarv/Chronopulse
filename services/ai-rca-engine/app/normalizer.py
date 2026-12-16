"""Turns raw stack traces into stable signatures, so that failures with the same cause group together.

Two traces of the same bug differ in run ids, timestamps, object hash codes, generated class names
and thread names. Those are replaced with placeholders, and so are worker ids: they hold a host
name, which must not reach the model, and they change on every restart, which would split one cause
into several incidents. File names, line numbers and host:port pairs
are kept: for one version of the code they are stable, and they say where and against what it failed.
"""

import hashlib
import math
import re
from collections import Counter
from dataclasses import dataclass

# Order matters: more specific patterns run before the ones they would otherwise be swallowed by.
_RULES: list[tuple[re.Pattern[str], str]] = [
    # "worker host-1-3fa9c2b1" (the server's lease-expiry message). Only a token with a digit or a
    # hyphen counts as an id, so ordinary words ("worker thread") are left alone.
    (re.compile(r"\bworker([\s=:]+)(?!<worker>)[\w.:-]*[\d-][\w.:-]*", re.IGNORECASE), r"worker\1<worker>"),
    (re.compile(r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b"), "<uuid>"),
    (re.compile(r"\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:[.,]\d+)?(?:Z|[+-]\d{2}:?\d{2})?"), "<ts>"),
    (re.compile(r"\$\$Lambda(?:\$\d+)?(?:/0x[0-9a-fA-F]+)?(?:\.\d+)?"), "$$Lambda<gen>"),
    (re.compile(r"\$Proxy\d+"), "$Proxy<gen>"),
    (re.compile(r"\$\$SpringCGLIB\$\$\d+"), "$$SpringCGLIB<gen>"),
    (re.compile(r"\b0x[0-9a-fA-F]+\b"), "<addr>"),
    (re.compile(r"@[0-9a-fA-F]{6,}\b"), "@<addr>"),
    (re.compile(r"VirtualThread\[#\d+\][^\s,)]*"), "<thread>"),
    (re.compile(r"\[(?:pool-\d+-thread-\d+|[A-Za-z][\w.-]*?-\d+)\]"), "[<thread>]"),
    (re.compile(r"\b(?:req|request|session|trace|span)[_-]?id[=:]\s*[\w-]+", re.IGNORECASE), "<id>"),
    (re.compile(r"\breq_[A-Za-z0-9]{10,}\b"), "<id>"),
    (re.compile(r"\b\d{10,}\b"), "<ts>"),  # epoch seconds or millis
]

_FRAME = re.compile(r"^at\s")
_OMITTED = re.compile(r"^\.\.\. \d+ (?:more|common frames omitted)$")
_EXCEPTION_HEADER = re.compile(r"^(?:Caused by:\s*|Suppressed:\s*)?([\w$]+(?:\.[\w$]+)+)(?::|$)")
_TOKEN = re.compile(r"[A-Za-z_][A-Za-z0-9_]+")
# Words every JVM stack trace is made of. Left in, they dominate the vectors and make unrelated
# traces look alike; the distinctive part is class names, methods, messages and hosts.
_STRUCTURAL = frozenset(
    "at caused by suppressed more common frames omitted java javax jdk sun base lang internal reflect invoke "
    "method native unknown source lambda gen proxy uuid ts addr thread id".split()
)

MAX_OUTER_FRAMES = 15
MAX_CAUSE_FRAMES = 5
FINGERPRINT_FRAMES = 5


@dataclass(frozen=True)
class Signature:
    text: str  # normalised, trimmed trace (or message) used for similarity and shown to Claude
    fingerprint: str  # identical for failures with the same exception types and top frames
    exception_type: str | None
    root_cause_type: str | None


def scrub(text: str) -> str:
    """Replaces the volatile parts of a trace or message with placeholders."""
    for pattern, replacement in _RULES:
        text = pattern.sub(replacement, text)
    return text


def normalize(trace: str) -> str:
    """Scrubs a stack trace and trims it: 15 frames of the outer exception, 5 of each cause."""
    out: list[str] = []
    budget = MAX_OUTER_FRAMES
    for raw in scrub(trace).splitlines():
        line = raw.strip()
        if not line or _OMITTED.match(line):
            continue
        if line.startswith(("Caused by:", "Suppressed:")):
            budget = MAX_CAUSE_FRAMES
            out.append(line)
        elif _FRAME.match(line):
            if budget > 0:
                out.append(line)
                budget -= 1
        else:
            out.append(line)  # exception header or a continued multi-line message
    return "\n".join(out)


def signature(stack_trace: str | None, error_message: str | None) -> Signature:
    """Signature of one failure, from its stack trace if it has one, otherwise from its message."""
    if stack_trace and stack_trace.strip():
        text = normalize(stack_trace)
        lines = text.splitlines()
        exception_type = _exception_type(lines[0]) if lines else None
        causes = [_exception_type(line) for line in lines if line.startswith("Caused by:")]
        root_cause = causes[-1] if causes else exception_type
        top_frames = [line for line in _outer_section(lines) if _FRAME.match(line)][:FINGERPRINT_FRAMES]
        key = "\n".join([exception_type or "?", root_cause or "?", *top_frames])
    else:
        text = scrub((error_message or "no error message").strip())
        exception_type = root_cause = None
        key = "message\n" + text
    return Signature(text, hashlib.sha256(key.encode()).hexdigest()[:16], exception_type, root_cause)


def _exception_type(line: str) -> str | None:
    match = _EXCEPTION_HEADER.match(line)
    return match.group(1) if match else None


def _outer_section(lines: list[str]) -> list[str]:
    section = []
    for line in lines:
        if line.startswith(("Caused by:", "Suppressed:")):
            break
        section.append(line)
    return section


def similarities(query: str, documents: list[str]) -> list[float]:
    """Cosine similarity of {@code query} to each document over TF-IDF vectors.

    IDF is computed over the documents plus the query, so tokens every trace shares (java, lang,
    reflect...) weigh little and the distinctive ones (class names, hosts, messages) dominate.
    Small corpora only: open incidents, not history.
    """
    corpus = [_tokens(d) for d in documents] + [_tokens(query)]
    df = Counter(token for doc in corpus for token in set(doc))
    n = len(corpus)
    idf = {token: math.log((1 + n) / (1 + count)) + 1 for token, count in df.items()}
    vectors = [_unit(_tfidf(doc, idf)) for doc in corpus]
    q = vectors[-1]
    return [sum(weight * v.get(token, 0.0) for token, weight in q.items()) for v in vectors[:-1]]


def _tokens(text: str) -> list[str]:
    return [t for t in (match.lower() for match in _TOKEN.findall(text)) if t not in _STRUCTURAL]


def _tfidf(tokens: list[str], idf: dict[str, float]) -> dict[str, float]:
    # Sublinear term frequency: a token on ten frames counts a bit more than on one, not ten times more.
    return {token: (1 + math.log(count)) * idf[token] for token, count in Counter(tokens).items()}


def _unit(vector: dict[str, float]) -> dict[str, float]:
    norm = math.sqrt(sum(w * w for w in vector.values()))
    return {t: w / norm for t, w in vector.items()} if norm else vector
