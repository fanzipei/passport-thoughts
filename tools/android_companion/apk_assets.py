"""Preserve Android resource headers when adding compiled bytecode."""
from pathlib import Path
import sys
from zipfile import ZipFile


def append_apk(apk, dex):
    with ZipFile(apk, "a") as output:
        for file in sorted(dex.glob("classes*.dex")):
            output.write(file, file.name)


if __name__ == "__main__":
    if sys.argv[1] == "--append-apk":
        append_apk(*(Path(arg) for arg in sys.argv[2:]))
    else:
        raise SystemExit("usage: apk_assets.py --append-apk APK DEX_DIRECTORY")
