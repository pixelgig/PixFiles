"""Usage: python benchmarks/run.py SOURCE_FILE DESTINATION_DIRECTORY"""
from pathlib import Path
from tempfile import TemporaryDirectory
import hashlib
import statistics
import subprocess
import sys

source, volume = map(lambda p: Path(p).resolve(strict=True), sys.argv[1:])
assert source.is_file() and volume.is_dir()
root = Path(__file__).resolve().parents[1] / "rust_core"

def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").digest()

expected = digest(source)
for strategy in ("default", "pipeline"):
    cmd = ["cargo", "build", "--release", "--locked", "--example", "bench"]
    if strategy == "pipeline":
        cmd += ["--features", strategy]
    subprocess.run(cmd, cwd=root, check=True)
    samples = []
    for _ in range(3):
        with TemporaryDirectory(dir=volume) as stage:
            samples.append(float(subprocess.check_output(
                [root / "target/release/examples/bench", source, stage])))
            if digest(Path(stage)/source.name) != expected:
                raise RuntimeError("Content verification failed")
    print(strategy, samples, "median MB/s", statistics.median(samples))
