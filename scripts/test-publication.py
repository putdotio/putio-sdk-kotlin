"""Exercise the signing gate against the actual Gradle publication."""

import runpy
import shutil
import sys
import tempfile
from pathlib import Path

check = runpy.run_path(str(Path(__file__).with_name("check-publication.py")))["check"]
root, version = Path(sys.argv[1]), sys.argv[2]
check(root, version)
with tempfile.TemporaryDirectory() as temp:
    copy = Path(temp) / "publication"
    relative = Path("io/put/putio-sdk-kotlin") / version
    folder = copy / relative
    shutil.copytree(root / relative, folder)
    for suffix in (".pom", ".module", ".jar", "-sources.jar", "-javadoc.jar", ".unexpected"):
        path = folder / f"putio-sdk-kotlin-{version}{suffix}"
        if suffix == ".unexpected":
            path.touch()
        elif suffix == ".jar":
            # Still a readable ZIP, but its digest no longer matches module metadata.
            with path.open("ab") as file:
                file.write(b"changed")
        elif suffix in (".pom", ".module"):
            path.write_text(path.read_text().replace(version, "0.0.0"))
        else:
            path.unlink()
        try:
            check(copy, version)
        except ValueError:
            pass
        else:
            raise AssertionError(f"Accepted invalid {suffix}")
        if suffix == ".unexpected":
            path.unlink()
        else:
            shutil.copyfile(root / relative / path.name, path)
