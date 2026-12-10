FROM python:3.11-slim

WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends libgomp1 \
    && rm -rf /var/lib/apt/lists/*

# CPU-only torch first, so sentence-transformers does not pull the multi-GB CUDA build.
RUN pip install --no-cache-dir torch --index-url https://download.pytorch.org/whl/cpu
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

# Bake the default encoder and the cat detector into the image: no Hugging Face download on each start.
ENV HF_HOME=/opt/hf
RUN python -c "from transformers import AutoImageProcessor, AutoModel, AutoProcessor, OwlViTForObjectDetection; \
AutoImageProcessor.from_pretrained('facebook/dinov2-base'); AutoModel.from_pretrained('facebook/dinov2-base'); \
AutoProcessor.from_pretrained('google/owlvit-base-patch32'); OwlViTForObjectDetection.from_pretrained('google/owlvit-base-patch32')"

COPY main.py chroma_store.py detector.py encoders.py ./

# Point CHROMA_PERSIST_DIR at a mounted volume in production, or vectors are lost on every redeploy.
ENV PORT=8001
EXPOSE 8001

# "::" listens on IPv4 and IPv6 (Railway's private network uses IPv6).
CMD ["sh", "-c", "exec uvicorn main:app --host :: --port ${PORT:-8001}"]
