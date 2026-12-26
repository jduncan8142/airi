FROM python:3.13-slim
COPY --from=ghcr.io/astral-sh/uv:latest /uv /usr/local/bin/uv
WORKDIR /app
COPY pyproject.toml uv.lock README.md ./
COPY src ./src
RUN uv sync --frozen --no-dev
ENV PATH="/app/.venv/bin:$PATH" AIRI_DB=/data/airi-server.db
RUN useradd --system --uid 10001 airi && mkdir /data && chown airi /data
USER airi
VOLUME /data
EXPOSE 8080
CMD ["airi-server", "serve", "--host", "0.0.0.0", "--port", "8080"]
