FROM python:3.12-slim-bookworm
RUN apt-get update && apt-get install -y --no-install-recommends fonts-noto-cjk libgomp1 && rm -rf /var/lib/apt/lists/*
WORKDIR /passport
COPY requirements.txt /passport/
RUN pip install --no-cache-dir -r requirements.txt
COPY companion.py render.py gateway.py page_wire.py /passport/tools/voice_companion/
RUN useradd --create-home passport && mkdir -p /passport/build && chown passport:passport /passport/build
USER passport
ENV PASSPORT_BIND=0.0.0.0 PASSPORT_ENV_FILE=/run/secrets/passport.env PYTHONUNBUFFERED=1
EXPOSE 8765
CMD ["python", "tools/voice_companion/gateway.py"]
