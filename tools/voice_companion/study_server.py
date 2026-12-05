"""Authenticated HTTPS research endpoint for the Android Passport companion."""
import argparse
import asyncio
from datetime import datetime, timedelta, timezone
import hashlib
import hmac
import ipaddress
from pathlib import Path
import secrets
import ssl

from aiohttp import web
from dotenv import dotenv_values

from companion import ROOT, Speech, StudyModel, decode_audio
from research import Research

AUDIO_LIMIT = 96_000


def create_app(research, speech, token):
    if len(token) < 24:
        raise ValueError("Study token must be at least 24 characters")
    lock = asyncio.Lock()
    expected = ("Bearer " + token).encode()

    async def run(request):
        if not hmac.compare_digest(request.headers.get("Authorization", "").encode(), expected):
            raise web.HTTPUnauthorized()
        if lock.locked():
            return web.json_response({"error": "研究服务正忙，请稍后重试。"}, status=429)
        async with lock:
            try:
                if request.content_type == "application/octet-stream":
                    audio = await request.read()
                    if not 0 < len(audio) <= AUDIO_LIMIT:
                        return web.json_response({"error": "录音为空或超出长度限制。"}, status=400)
                    question = await asyncio.to_thread(speech.transcribe, decode_audio(audio))
                    if not question:
                        return web.json_response({"error": "没有识别到清晰语音。"}, status=422)
                elif request.content_type == "application/json":
                    body = await request.json()
                    question = body.get("question", "") if isinstance(body, dict) else ""
                    if not isinstance(question, str) or not 0 < len(question.strip()) <= 500:
                        return web.json_response({"error": "请输入 1–500 字的学习需求。"}, status=400)
                else:
                    raise web.HTTPUnsupportedMediaType()
                deck = await asyncio.to_thread(research.run, question)
                return web.json_response(deck)
            except web.HTTPException:
                raise
            except ValueError as error:
                print(f"Study request failed: {type(error).__name__}", flush=True)
                return web.json_response({"error": "没有获得足够的资料或有效卡片，请换个更具体的主题再试。"}, status=422)
            except Exception as error:
                print(f"Study request failed: {type(error).__name__}", flush=True)
                return web.json_response({"error": "研究服务或模型暂时不可用。"}, status=502)

    app = web.Application(client_max_size=AUDIO_LIMIT + 1024)
    app.router.add_post("/study/v1/research", run)
    return app


def local_tls(bind, output, port):
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    from cryptography.x509.oid import NameOID

    output.mkdir(parents=True, exist_ok=True)
    cert_path, key_path, token_path = (output / name for name in ("cert.pem", "key.pem", "token.txt"))
    ip = ipaddress.ip_address(bind)
    existing = x509.load_pem_x509_certificate(cert_path.read_bytes()) if cert_path.exists() else None
    if existing:
        addresses = existing.extensions.get_extension_for_class(x509.SubjectAlternativeName).value
        if ip not in addresses.get_values_for_type(x509.IPAddress) or not key_path.exists():
            existing = None
    now = datetime.now(timezone.utc)
    if existing and existing.not_valid_after_utc < now + timedelta(days=7):
        existing = None
    if existing is None:
        key = ec.generate_private_key(ec.SECP256R1())
        subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Passport Study Local")])
        cert = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject).public_key(key.public_key())
                .serial_number(x509.random_serial_number()).not_valid_before(now - timedelta(minutes=5))
                .not_valid_after(now + timedelta(days=365))
                .add_extension(x509.SubjectAlternativeName([x509.IPAddress(ip)]), critical=False)
                .sign(key, hashes.SHA256()))
        cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
        key_path.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                                serialization.NoEncryption()))
    else:
        cert = existing
    if not token_path.exists():
        token_path.write_text(secrets.token_urlsafe(32), encoding="ascii")
    token = token_path.read_text().strip()
    digest = hashlib.sha256(cert.public_bytes(serialization.Encoding.DER)).hexdigest()
    config = output / "phone-connection.txt"
    host = f"[{bind}]" if ip.version == 6 else bind
    config.write_text(f"https://{host}:{port}\n{token}\n{digest}\n", encoding="ascii")
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert_path, key_path)
    return token, context, config


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", default=8770, type=int)
    parser.add_argument("--env", default=ROOT / ".env", type=Path)
    parser.add_argument("--output", default=ROOT / "build" / "study-server", type=Path)
    parser.add_argument("--proxy", action="store_true", help="Use a trusted HTTPS reverse proxy in front of loopback")
    args = parser.parse_args()
    settings = dotenv_values(args.env, interpolate=False)
    if args.proxy:
        if not ipaddress.ip_address(args.bind).is_loopback:
            parser.error("--proxy binds only to loopback")
        token, context = settings.get("PASSPORT_STUDY_TOKEN") or "", None
    else:
        token, context, config = local_tls(args.bind, args.output, args.port)
        print(f"Phone configuration saved to {config}", flush=True)
    research = Research(StudyModel(args.env), settings.get("BRAVE_SEARCH_API_KEY"))
    web.run_app(create_app(research, Speech("base"), token), host=args.bind, port=args.port, ssl_context=context,
                access_log=None)


if __name__ == "__main__":
    main()
