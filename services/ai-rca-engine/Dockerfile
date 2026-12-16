# ai-rca-engine: Python 3.12, dependencies installed by uv from the lockfile, runs as a non-root user.
FROM python:3.12-slim

COPY --from=ghcr.io/astral-sh/uv:0.11.26 /uv /uvx /bin/

WORKDIR /app
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PYTHON_DOWNLOADS=never

# Optional: an Artifactory PyPI remote repository (its .../simple URL), for a build server without
# internet access. `uv sync --frozen` always downloads from the URLs written in uv.lock (pypi.org), so
# with a mirror the lock's exact versions are exported and installed through it instead. The hashes
# in the export make the install refuse any file that differs from the one the lock recorded.
ARG PYPI_MIRROR_URL=

# Dependencies first, so code changes don't reinstall them.
COPY pyproject.toml uv.lock .python-version ./
RUN if [ -n "$PYPI_MIRROR_URL" ]; then \
        uv export --frozen --no-dev --no-emit-project -o /tmp/requirements.txt \
        && uv venv \
        && uv pip install --index-url "$PYPI_MIRROR_URL" -r /tmp/requirements.txt; \
    else \
        uv sync --frozen --no-dev --no-install-project; \
    fi

COPY app ./app

RUN useradd --create-home --uid 10001 rca && mkdir -p /data && chown rca /data
USER rca

ENV PATH="/app/.venv/bin:$PATH" \
    RCA_DATABASE_URL="sqlite+aiosqlite:////data/rca.db"
EXPOSE 8000
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
