"""Exercise the Bash installer only against a disposable Pentaho directory."""
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

root = Path(__file__).resolve().parents[3]
script = root / "install-ferron-output.sh"
package = root / "target/pdi-output/ferron-output.zip"
bash = os.environ.get("BASH_EXE", "bash")


def run(home, *args, success=True, fail_move=False, no_cygpath=False, fail_find=False):
    command = [bash, str(script), *args]
    if no_cygpath:
        command = [bash, "-c", """
            command() {
                if [[ $1 == -v && $2 == cygpath ]]; then return 1; fi
                builtin command "$@"
            }
            source "$0"
        """, str(script), *args]
    if fail_find:
        command = [bash, "-c", 'find() { return 1; }; source "$0"', str(script)]
    if fail_move:
        command = [bash, "-c", """
            mv() {
                if [[ $1 == */.install-ferron-output.*/ferron-output ]]; then return 1; fi
                command mv "$@"
            }
            source "$0"
        """, str(script)]
    result = subprocess.run(command, env=dict(os.environ, PDI_HOME=str(home)),
                            cwd=home, capture_output=True, timeout=90)
    if success:
        assert not result.stderr.strip(), result.stderr
    assert (result.returncode == 0) == success, (result.stdout, result.stderr)


def test_install_output():
    with tempfile.TemporaryDirectory(prefix="Pentaho test ") as tmp:
        home = Path(tmp)
        (home / "spoon.sh").touch()
        plugins = home / "plugins"
        plugins.mkdir()
        other = plugins / "ferron-input"
        other.mkdir()
        target = plugins / "ferron-output"
        run(home)
        with zipfile.ZipFile(package) as archive:
            assert (target / "ferron-output.jar").read_bytes() == archive.read("ferron-output/ferron-output.jar")
        marker = target / "old.txt"
        marker.write_text("original")
        bad = home / "bad.zip"
        with zipfile.ZipFile(bad, "w") as archive:
            archive.writestr("ferron-output/ferron-output.jar", "invalid")
        run(home, str(bad), success=False)
        assert marker.exists()
        run(home, fail_find=True, success=False)
        assert marker.exists() and not list((home / "backups").iterdir())
        run(home, fail_move=True, success=False)
        assert marker.exists() and not list((home / "backups").iterdir())
        run(home, str(package), no_cygpath=True)
        backups = list((home / "backups").iterdir())
        assert len(backups) == 1 and (backups[0] / "old.txt").read_text() == "original"
        assert other.is_dir() and not marker.exists()
        print("Fresh install, invalid ZIP, rollback, backup and upgrade passed")


if __name__ == "__main__":
    test_install_output()
