"""Run from any directory with JAVA_HOME set and rustc on PATH."""
import os
from pathlib import Path
import subprocess

src = Path(__file__).resolve().parent
out = src.parents[2] / "target/output-bench"
out.mkdir(parents=True, exist_ok=True)
jdk = Path(os.environ["JAVA_HOME"]) / "bin"
worker = out / ("worker.exe" if os.name == "nt" else "worker")
subprocess.run(["rustc", "--edition=2021", "-O", src / "worker.rs", "-o", worker], check=True)
subprocess.run([jdk / "javac", "-encoding", "UTF-8", "-d", out, src / "OutputBench.java"], check=True)
with (out / "results.csv").open("w") as results:
    subprocess.run([jdk / "java", "-Xms512m", "-Xmx512m", "-cp", out, "OutputBench", worker],
                   stdout=results, check=True, timeout=300)
print(out / "results.csv")
