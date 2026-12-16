"""A local stand-in for the Messages API (POST /v1/messages).

The real Anthropic SDK is pointed at it with base_url, so tests exercise the whole client path:
the request the SDK builds (model, headers, structured-output schema) and its parsing of
real-shaped responses. Nothing leaves the machine and no API key is needed.
"""

import json
import threading
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any


class FakeClaude:
    def __init__(self) -> None:
        self.requests: list[dict[str, Any]] = []
        self._replies: deque[tuple[int, dict[str, Any]]] = deque()
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self) -> None:  # noqa: N802 - http.server naming
                length = int(self.headers.get("content-length", 0))
                body = json.loads(self.rfile.read(length) or b"{}")
                fake.requests.append(
                    {"path": self.path, "headers": {k.lower(): v for k, v in self.headers.items()}, "body": body}
                )
                status, payload = (
                    fake._replies.popleft()
                    if fake._replies
                    else (500, {"type": "error", "error": {"type": "api_error", "message": "no scripted reply"}})
                )
                data = json.dumps(payload).encode()
                self.send_response(status)
                self.send_header("content-type", "application/json")
                self.send_header("request-id", "req_test")
                self.send_header("content-length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def log_message(self, *args: Any) -> None:
                pass

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)

    def start(self) -> "FakeClaude":
        self._thread.start()
        return self

    def stop(self) -> None:
        self._server.shutdown()
        self._server.server_close()

    @property
    def url(self) -> str:
        host, port = self._server.server_address
        return f"http://{host}:{port}"

    # --- scripted replies ---

    def reply_report(
        self,
        report: dict[str, Any],
        *,
        model: str = "claude-opus-5-5",
        stop_reason: str = "end_turn",
        fallback_from: str | None = None,
    ) -> None:
        content: list[dict[str, Any]] = []
        iterations = [{"type": "message", "input_tokens": 1800, "output_tokens": 600}]
        if fallback_from:  # the requested model declined; the fallback model answered
            content.append({"type": "fallback", "from": {"model": fallback_from}, "to": {"model": model}})
            iterations.append({"type": "fallback_message", "input_tokens": 1800, "output_tokens": 600})
        content += [
            {"type": "thinking", "thinking": "", "signature": "sig-test"},
            {"type": "text", "text": json.dumps(report)},
        ]
        self._replies.append((200, _message(model, content, stop_reason, iterations)))

    def reply_refusal(self, category: str | None = "cyber") -> None:
        message = _message(
            "claude-opus-5-5", [], "refusal", [{"type": "message", "input_tokens": 1800, "output_tokens": 0}]
        )
        message["stop_details"] = {"type": "refusal", "category": category, "explanation": "declined"}
        self._replies.append((200, message))

    def reply_error(self, status: int, error_type: str, message: str) -> None:
        self._replies.append((status, {"type": "error", "error": {"type": error_type, "message": message}}))


def _message(
    model: str, content: list[dict[str, Any]], stop_reason: str, iterations: list[dict[str, Any]]
) -> dict[str, Any]:
    return {
        "id": "msg_test",
        "type": "message",
        "role": "assistant",
        "model": model,
        "content": content,
        "stop_reason": stop_reason,
        "stop_sequence": None,
        "usage": {"input_tokens": 1800, "output_tokens": 600, "iterations": iterations},
    }
