"""Install the pinned multilingual ONNX reranker without sending any application data."""

import hashlib
import os
import subprocess
import tempfile
from pathlib import Path

REPO = "cross-encoder/mmarco-mMiniLMv2-L12-H384-v1"
REVISION = "1427fd652930e4ba29e8149678df786c240d8825"
MODEL_DIR = Path(
    os.environ.get("GROUNDEDRUN_RERANKER_DIR", Path.home() / ".groundedrun/models/mmarco-minilm-v1")
)
# The published signed int8 ARM64 and AVX512 files have identical SHA-256 digests.
FILES = {
    "onnx/model_qint8_arm64.onnx": "1825907d6c1a9001ff78124780bbde20a614a8c3df3b63409cf3c72c6fe5c8b4",
    "tokenizer.json": "62c24cdc13d4c9952d63718d6c9fa4c287974249e16b7ade6d5a85e7bbb75626",
}


def digest(path):
    checksum = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            checksum.update(block)
    return checksum.hexdigest()


def install():
    MODEL_DIR.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=MODEL_DIR) as tmp:
        for name, expected in FILES.items():
            target = MODEL_DIR / Path(name).name
            if target.is_file() and digest(target) == expected:
                print("Verified", target)
                continue
            staged = Path(tmp) / target.name
            url = f"https://huggingface.co/{REPO}/resolve/{REVISION}/{name}"
            print("Downloading", name, flush=True)
            subprocess.run(
                [
                    "curl",
                    "--fail",
                    "--location",
                    "--silent",
                    "--show-error",
                    "--proto",
                    "=https",
                    "--connect-timeout",
                    "15",
                    "--max-time",
                    "240",
                    "--retry",
                    "2",
                    "-o",
                    staged,
                    url,
                ],
                check=True,
            )
            if digest(staged) != expected:
                raise ValueError(f"SHA-256 mismatch for {name}")
        for staged in Path(tmp).iterdir():
            staged.replace(MODEL_DIR / staged.name)
            print("Installed", staged.name)


if __name__ == "__main__":
    install()
