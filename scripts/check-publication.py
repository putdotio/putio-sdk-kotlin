"""Check the Maven local publication before sending it to the signing job."""

import hashlib
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check(root, version):
    require(re.fullmatch(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)", version, re.ASCII),
            "Expected a stable version")
    name = "putio-sdk-kotlin"
    folder = root / "io/put" / name / version
    prefix = f"{name}-{version}"
    jars = {prefix + suffix for suffix in (".jar", "-sources.jar", "-javadoc.jar")}
    files = jars | {prefix + ".module", prefix + ".pom"}
    require({p.name for p in folder.iterdir()} == files, "Unexpected publication contents")
    for file in files:
        path = folder / file
        require(path.is_file() and not path.is_symlink(), f"Invalid artifact: {file}")
        if file in jars:
            with ZipFile(path) as jar:
                require(jar.testzip() is None, f"Corrupt archive: {file}")

    pom = ET.parse(folder / (prefix + ".pom"))
    module = json.loads((folder / (prefix + ".module")).read_text())
    expected = ["io.put", name, version]
    require([pom.findtext("{*}" + key) for key in ("groupId", "artifactId", "version")] == expected,
            "Unexpected POM coordinates")
    require([module["component"][key] for key in ("group", "module", "version")] == expected,
            "Unexpected module coordinates")
    referenced = set()
    for variant in module["variants"]:
        for artifact in variant.get("files", []):
            file = artifact["name"]
            require(file in jars and artifact["url"] == file, "Unexpected module file")
            digest = hashlib.sha256((folder / file).read_bytes()).hexdigest()
            require(digest == artifact["sha256"], f"Module checksum mismatch: {file}")
            referenced.add(file)
    require({prefix + ".jar", prefix + "-sources.jar"} <= referenced, "Missing module artifacts")


if __name__ == "__main__":
    check(Path(sys.argv[1]), sys.argv[2])
