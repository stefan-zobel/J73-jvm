#!/usr/bin/env python3
"""Build the release archive target/j73-jvm-VERSION.zip.

Usage: release.py

The archive holds the jar, the start scripts, the profiles, the User's Guide and its example
programs in one directory j73-jvm-VERSION. Build the jar and the guide first:

  ./mvnw -o -q verify
  manual/build.sh pdf        (on Linux or in WSL, see manual/README.md)

VERSION is the version in pom.xml. The script stops if the jar or the guide is missing or older
than its sources, or if the version of the guide does not begin the version of J73-jvm.
"""
import os, re, sys, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
EXECUTABLE = ("bin/j73",)
# What the examples of the guide are made of; configurations and recorded outputs stay out.
EXAMPLE_FILES = (".jov", ".java", ".properties", ".txt", ".BusDevice")


def path(*parts):
    return os.path.join(ROOT, *parts)


def tree(*parts):
    for base, dirs, names in os.walk(path(*parts)):
        dirs.sort()
        for n in sorted(names):
            yield os.path.join(base, n)


def require_newer(product, sources, how):
    if not os.path.isfile(product):
        sys.exit(f"{product} is missing; build it with {how}")
    newest = max(sources, key=os.path.getmtime)
    if os.path.getmtime(product) < os.path.getmtime(newest):
        sys.exit(f"{product} is older than {newest}; build it with {how}")


def main():
    if len(sys.argv) > 1:
        sys.exit(__doc__)
    with open(path("pom.xml"), encoding="utf-8") as f:
        version = re.search(r"<version>([^<]*)</version>", f.read()).group(1)
    with open(path("manual", "VERSION"), encoding="utf-8") as f:
        guide = f.read().strip()
    if not (version + ".").startswith(guide + "."):
        sys.exit(f"the guide has version {guide}, J73-jvm {version}")
    jar = path("target", "j73-jvm.jar")
    pdf = path("manual", "build", "book.pdf")
    require_newer(jar, [path("pom.xml"), *tree("src", "main"), *tree("testdata", "profiles")],
                  "./mvnw -o -q verify")
    require_newer(pdf, [path("manual", "book.tex"), path("manual", "preamble.tex"), path("manual", "VERSION"),
                        *tree("manual", "chapters"), *tree("manual", "examples")], "manual/build.sh pdf")
    files = [(jar, "lib/j73-jvm.jar"), (pdf, "j73-jvm-guide.pdf"), (path("LICENSE"), "LICENSE")]
    files += [(path("scripts", n), "bin/" + n) for n in ("j73", "j73.cmd", "j73.ps1", "aot-training.jov")]
    files += [(p, "profiles/" + os.path.basename(p)) for p in tree("testdata", "profiles")]
    examples = path("manual", "examples")
    files += [(p, "examples/" + os.path.relpath(p, examples).replace(os.sep, "/"))
              for p in tree("manual", "examples") if p.endswith(EXAMPLE_FILES)]
    top = f"j73-jvm-{version}"
    archive = path("target", top + ".zip")
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as z:
        with open(path("scripts", "release-readme.txt"), encoding="utf-8") as f:
            z.writestr(f"{top}/README.txt", f.read().replace("@VERSION@", version))
        for source, name in sorted(files, key=lambda f: f[1]):
            info = zipfile.ZipInfo.from_file(source, f"{top}/{name}")
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3      # Unix, so that the mode is honored
            info.external_attr = (0o100755 if name in EXECUTABLE else 0o100644) << 16
            with open(source, "rb") as f:
                z.writestr(info, f.read())
    print(f"{archive}: {len(files) + 1} files, {os.path.getsize(archive)} bytes")


if __name__ == "__main__":
    main()
