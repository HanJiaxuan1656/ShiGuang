"""Extract only pinned offline models from an official release APK. Never executes it."""
import argparse
import hashlib
from pathlib import Path
import shutil
import tempfile
import urllib.request
import zipfile

URL = "https://github.com/HanJiaxuan1656/ShiGuang/releases/download/v0.2.0/ShiGuang-0.2.0.apk"
FILES = {
    "det.onnx": "d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9",
    "ppocr_keys_v1.txt": "a1c84d9bdb9ab29043c58896224d32941783eb821629618416dcb08f12886492",
    "rec.onnx": "48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b",
    "sface.onnx": "2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a",
    "text.onnx": "6f80fc8eb405a8acbcde3816cc4928111cac896b3efffba55707b79b654090b2",
    "visual.onnx": "4d43cff5875eb18c7f2f9de62c2840c0d7e45435153466b190ea9af4743cb448",
    "vocab.txt": "45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c",
    "vosk.zip": "3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, help="Local ShiGuang release APK")
    parser.add_argument("--out", type=Path, default=Path(__file__).resolve().parents[1] / "app/src/main/assets")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.out) as temp:
        folder = Path(temp)
        apk = args.apk
        if not apk:
            apk = folder / "release.apk"
            with urllib.request.urlopen(URL, timeout=90) as response, apk.open("wb") as target:
                shutil.copyfileobj(response, target)
        with zipfile.ZipFile(apk) as archive:
            for name, digest in FILES.items():
                entry = archive.getinfo("assets/" + name)
                if entry.file_size > 160_000_000:
                    raise ValueError(f"Oversized model: {name}")
                file = folder / name
                with archive.open(entry) as src, file.open("wb") as dest:
                    shutil.copyfileobj(src, dest)
                with file.open("rb") as src:
                    if hashlib.file_digest(src, "sha256").hexdigest() != digest:
                        raise ValueError(f"Digest mismatch: {name}")
        for name in FILES:
            (folder / name).replace(args.out / name)
        print(f"Verified and installed {len(FILES)} model files in {args.out}")


if __name__ == "__main__":
    main()
