"""Provision MyLLM and the local research settings over Android debugging."""
import argparse
import json
import os
from pathlib import Path
import subprocess

from dotenv import dotenv_values

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "io.github.passportlink.test"


def install(adb, device, env):
    myllm_key = os.environ.get("MYLLM_API_KEY", "").strip()
    if not myllm_key or len(myllm_key) > 4096 or any(char.isspace() for char in myllm_key):
        raise SystemExit("Configure MYLLM_API_KEY in the calling environment.")
    config = dotenv_values(env, interpolate=False)
    keys = ("API_SOURCE", "API_KEY", "API_MODEL", "API_BASE_URL", "BRAVE_SEARCH_API_KEY")
    settings = {key: config[key] for key in keys if config.get(key)}
    if not all(settings.get(key) for key in keys[:3]):
        raise SystemExit("Missing API_SOURCE, API_KEY or API_MODEL in the local .env.")
    if settings["API_SOURCE"].upper() not in {"KIMI-CODE", "OPENAI-COMPATIBLE"}:
        raise SystemExit("Unsupported API_SOURCE.")
    if settings["API_SOURCE"].upper() == "OPENAI-COMPATIBLE" and not settings.get("API_BASE_URL", "").startswith("https://"):
        raise SystemExit("API_BASE_URL must use HTTPS.")
    command = [str(adb), "-s", device]
    apps = ROOT / "build" / "android-companion"
    staging_apk = apps / "Passport-Thoughts-Provisioning.apk"
    runtime_apk = apps / "Passport-Thoughts.apk"
    if not (staging_apk.is_file() and runtime_apk.is_file()):
        raise SystemExit("Build both the runtime APK and the LocalProvisioning variant first.")
    subprocess.run([*command, "install", "--no-incremental", "-r", str(staging_apk)], check=True)
    try:
        for name, data in (("myllm-key", myllm_key), ("thought-model.json", json.dumps(settings))):
            write = f"umask 077; mkdir -p files && cat > files/{name}.in && mv files/{name}.in files/{name}"
            subprocess.run([*command, "shell", "-T", f"run-as {PACKAGE} sh -c '{write}'"],
                           input=data.encode(), check=True)
    finally:
        subprocess.run([*command, "install", "--no-incremental", "-r", str(runtime_apk)], check=True)
    print("Model settings saved in the app's private storage; production APK restored.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("device")
    parser.add_argument("--env", type=Path, default=ROOT / ".env")
    parser.add_argument("--adb", type=Path, default=ROOT / "build/android-tools/sdk/platform-tools/adb.exe")
    args = parser.parse_args()
    install(args.adb, args.device, args.env)
