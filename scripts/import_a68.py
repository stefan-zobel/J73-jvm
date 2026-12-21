#!/usr/bin/env python3
"""Import ALGOL 68 Rosetta Code solutions with their a68j output as reference outputs.

Usage:  import_a68.py <a68j rosetta dir> <a68j backend jar> <J73 testdata dir> <name>...

The a68j project prepares the ALGOL 68 solutions of Rosetta Code for ga68 and a68j and lists in
passing.txt the solutions whose output and exit status agree between ga68 and a68j. For a J73
solution that follows the ALGOL 68 program, that output is an independent oracle.

For every name (as in passing.txt), copies the prepared program and runs it with a68j:
    <a68j>/<name>.a68  ->  <J73>/corpus/rosetta/<Task>/a68/<name>/src.a68
    stdout, stderr     ->  .../stdout.txt, .../stderr.txt
    exit status        ->  .../case.json
<Task> is the slug of the task title in the header of the program, as extract_rosetta.py forms
it; a task directory that does not exist yet gets a task.txt. Names that are not in passing.txt
are refused. <J73>/corpus/rosetta/a68-import.json records the origin and all imported names;
importing a name again replaces its copy. The a68j tree is only read.
"""
import json
import os
import re
import shutil
import subprocess
import sys
import time


def slug(title):
    return re.sub(r"[^A-Za-z0-9._-]+", "_", title).strip("_")


def header(path):
    with open(path, encoding="utf-8") as f:
        head = f.read(1500)
    m = re.search(r'task "(.*?)", ALGOL 68 solution', head, re.S)
    u = re.search(r"(https://rosettacode\.org/wiki/\S+?)(?:#ALGOL_68)?\s", head)
    if not m or not u:
        raise SystemExit(path + ": no task title or URL in the header")
    return re.sub(r"\s+", " ", m.group(1)), u.group(1)


def main():
    a68, jar, j73, names = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4:]
    rosetta = os.path.join(j73, "corpus", "rosetta")
    with open(os.path.join(a68, "passing.txt"), encoding="utf-8") as f:
        passing = {line.strip() for line in f if line.strip()}
    java = os.path.join(os.environ["JAVA_HOME"], "bin", "java") if "JAVA_HOME" in os.environ else "java"
    meta_path = os.path.join(rosetta, "a68-import.json")
    meta = {"names": {}}
    if os.path.exists(meta_path):
        with open(meta_path, encoding="utf-8") as f:
            meta = json.load(f)
    for name in names:
        if name not in passing:
            raise SystemExit(name + ": not in passing.txt")
        src = os.path.join(a68, name + ".a68")
        title, url = header(src)
        task = slug(title)
        tdir = os.path.join(rosetta, task)
        if not os.path.exists(os.path.join(tdir, "task.txt")):
            os.makedirs(tdir, exist_ok=True)
            with open(os.path.join(tdir, "task.txt"), "w", encoding="utf-8", newline="\n") as f:
                f.write(title + "\n" + url + "\n")
        dst = os.path.join(tdir, "a68", name)
        if os.path.exists(dst):
            shutil.rmtree(dst)
        os.makedirs(dst)
        shutil.copyfile(src, os.path.join(dst, "src.a68"))
        t0 = time.time()
        r = subprocess.run([java, "-jar", jar, "-run", name + ".a68"], cwd=a68,
                           capture_output=True, timeout=120)
        seconds = round(time.time() - t0, 2)
        for fname, data in (("stdout.txt", r.stdout), ("stderr.txt", r.stderr)):
            with open(os.path.join(dst, fname), "wb") as f:
                f.write(data.replace(b"\r\n", b"\n"))
        case = {"task": title, "url": url, "name": name, "oracle": "a68j",
                "exit_status": r.returncode, "seconds": seconds}
        with open(os.path.join(dst, "case.json"), "w", encoding="utf-8", newline="\n") as f:
            json.dump(case, f, indent=1)
            f.write("\n")
        meta["names"][name] = task
        print(name, task, r.returncode, seconds)
    meta["source"] = "a68j tests/rosetta"
    meta["runner"] = os.path.basename(jar)
    meta["names"] = dict(sorted(meta["names"].items()))
    meta["count"] = len(meta["names"])
    with open(meta_path, "w", encoding="utf-8", newline="\n") as f:
        json.dump({k: meta[k] for k in ("source", "runner", "count", "names")}, f, indent=1)
        f.write("\n")


if __name__ == "__main__":
    main()
