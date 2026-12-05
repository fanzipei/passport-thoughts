"""Stage research resources and preserve Android resource headers when adding bytecode."""
from pathlib import Path
import shutil
import sys
from zipfile import ZipFile


def prepare(staging):
    resources = staging / "res" / "raw"
    resources.mkdir(parents=True, exist_ok=True)
    rules = Path(__file__).resolve().parents[2] / "skills" / "passport-study-cards" / "references"
    for name in ("planner.txt", "composer.txt"):
        shutil.copyfile(rules / name, resources / ("study_" + name))
    shutil.copyfile(rules / "source-seeds.json", resources / "study_source_seeds.json")


def append_apk(apk, dex):
    with ZipFile(apk, "a") as output:
        for file in sorted(dex.glob("classes*.dex")):
            output.write(file, file.name)


if __name__ == "__main__":
    if sys.argv[1] == "--append-apk":
        append_apk(*(Path(arg) for arg in sys.argv[2:]))
    else:
        prepare(Path(sys.argv[1]))
