#!/usr/bin/env python3
"""Import the golden cases of the CLU-jvm project as reference outputs for Rosetta Code tasks.

Usage:  import_clu_golden.py <CLU testdata dir> <J73 testdata dir>

The CLU golden cases are Rosetta Code solutions whose standard output, standard error and exit
status were produced by the reference CLU implementation (PCLU). A J73 solution of the same task
that follows the CLU program reproduces that output, which makes the output an independent oracle.

Copies, byte for byte, every case of the sets `golden` and `golden-solutions`:
    <CLU>/<set>/<Task>/<prog>/{case.json, src.clu, stdout.txt, stderr.txt, stdin.txt, args.txt, files/}
to
    <J73>/corpus/rosetta/<Task>/clu/<set>/<prog>/...
and writes <J73>/corpus/rosetta/clu-import.json with the source commit and the counts.
Existing copies are replaced. The CLU tree is only read.
"""
import json
import os
import shutil
import subprocess
import sys

SETS = ["golden", "golden-solutions"]


def commit_of(path):
    try:
        out = subprocess.run(["git", "-C", path, "log", "-1", "--format=%H"],
                             capture_output=True, text=True, check=True)
        return out.stdout.strip()
    except Exception:  # noqa: BLE001
        return "unknown"


def main():
    clu, j73 = sys.argv[1], sys.argv[2]
    rosetta = os.path.join(j73, "corpus", "rosetta")
    counts = {}
    tasks = set()
    for s in SETS:
        root = os.path.join(clu, s)
        n = 0
        for task in sorted(os.listdir(root)):
            tdir = os.path.join(root, task)
            if not os.path.isdir(tdir):
                continue
            for prog in sorted(os.listdir(tdir)):
                src = os.path.join(tdir, prog)
                if not os.path.isfile(os.path.join(src, "case.json")):
                    continue
                dst = os.path.join(rosetta, task, "clu", s, prog)
                if os.path.exists(dst):
                    shutil.rmtree(dst)
                shutil.copytree(src, dst)
                n += 1
                tasks.add(task)
        counts[s] = n
    info = {
        "source": "CLU-jvm testdata",
        "commit": commit_of(os.path.dirname(os.path.abspath(clu))),
        "cases": counts,
        "tasks": len(tasks),
    }
    with open(os.path.join(rosetta, "clu-import.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(info, f, indent=1)
        f.write("\n")
    print(json.dumps(info, indent=1))


if __name__ == "__main__":
    main()
