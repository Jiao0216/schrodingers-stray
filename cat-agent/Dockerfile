FROM python:3.11-slim

WORKDIR /app

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY api.py ai_service.py llm_router.py ./
COPY knowledge ./knowledge

ENV PORT=8000
EXPOSE 8000

# "::" listens on IPv4 and IPv6 (Railway's private network uses IPv6).
CMD ["sh", "-c", "exec uvicorn api:app --host :: --port ${PORT:-8000}"]
