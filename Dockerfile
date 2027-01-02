FROM python:3.12-slim@sha256:d348349087e79cfc52b4a3eda389c62ff9cee8f71f01cafb9e0f4e3e7eb70c14

WORKDIR /app

COPY --chown=root:root requirements.txt /app/
RUN pip install --no-cache-dir --require-hashes -r /app/requirements.txt

RUN groupadd -r appuser \
    && useradd -r -g appuser --no-create-home --shell /usr/sbin/nologin appuser \
    && mkdir -p /app/data \
    && chown -R appuser:appuser /app/data

COPY --chown=root:root app.py db.py fcm.py security.py /app/
COPY --chown=root:root static /app/static

RUN chmod -R a-w /app/app.py /app/db.py /app/fcm.py /app/security.py /app/static

USER appuser

ENV PYTHONDONTWRITEBYTECODE=1
ENV PYTHONUNBUFFERED=1
ENV PORT=8080
ENV DB_PATH=/app/data/tunnel.db

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=5s --retries=3 \
  CMD python3 -c "import os, urllib.request; urllib.request.urlopen(f'http://127.0.0.1:{os.environ.get(\"PORT\", \"8080\")}/health', timeout=3)" || exit 1

CMD ["python3", "app.py"]
