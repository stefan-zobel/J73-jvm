#!/usr/bin/env python3
"""Build testdata/corpus/rosetta from the cache of fetch_rosetta.py, and classify the tasks.

Usage:  extract_rosetta.py <cachedir> <J73 testdata dir>

Per task, below <testdata>/corpus/rosetta/<slug>/:
    task.txt                  title and URL
    description.wiki          the task description (wikitext before the first language section)
    expected/task-<k>.txt     <pre> blocks of the description (sample output)
    expected/<Lang>-<k>.txt   <pre> blocks of the sections of the reference languages
    jovial/prog<k>.jov        code of a JOVIAL section, if the page has one
The folder clu/ (import_clu_golden.py) is left alone.

<testdata>/corpus/rosetta/tasks.tsv lists all programming tasks with
    task, slug, url, clu_cases, outputs, needs, tier, note
where `needs` are features a solution probably needs beyond the core language and `tier` is
    A  a PCLU-verified CLU output exists and no special needs were detected
    B  a CLU output exists, but the task has special needs
    C  only outputs from the Rosetta Code page exist
    X  probably out of scope (graphics, GUI, sound, network, concurrency, external libraries)
The classification is a heuristic starting point for choosing tasks, not a verdict.
"""
import html
import json
import os
import re
import sys

REF_LANGS = ["CLU", "JOVIAL", "Python", "Java", "C", "Go", "Wren", "ALGOL 68", "Ada",
             "Pascal", "Julia", "Phix", "Nim", "Rust"]
HEADER = re.compile(r"^==\s*\{\{\s*header\s*\|\s*([^}|]+?)\s*(?:\|[^}]*)?\}\}.*?==\s*$", re.M | re.I)
CODE = re.compile(r"<(syntaxhighlight|lang)\b([^>]*)>(.*?)</\1\s*>", re.S | re.I)
PRE = re.compile(r"<pre\b[^>]*>(.*?)</pre\s*>", re.S | re.I)

OUT_OF_SCOPE = re.compile(
    r"\b(graphic|draw(ing)?|plot|GUI|window|widget|animat|sound|audio|music|tone|"
    r"socket|HTTP|URL|web ?page|e-?mail|XML|JSON|SQL|database|thread|concurren|parallel|"
    r"semaphore|mutex|image|bitmap|pixel|PPM|mouse|keyboard|joystick|terminal control|"
    r"cursor|colou?r|OpenGL|canvas|turtle|fractal|clock|sleep|signal handl|"
    r"shared library|foreign function|DLL|reflection|introspection|object-oriented|"
    r"inheritance|polymorphism|closures|higher-order|anonymous function|generic|"
    r"exceptions)\b", re.I)
NEEDS = {
    "stdin": re.compile(r"\b(read (a |the )?(line|input|number)|user input|from the user|"
                        r"standard input|stdin|keyboard input|prompt)\b", re.I),
    "float": re.compile(r"\b(floating|decimal places|real number|square root|sqrt|"
                        r"\bpi\b|sine|cosine|logarithm|exponential)\b", re.I),
    "bignum": re.compile(r"\b(arbitrary[- ]precision|big ?num|big integer|bignum|"
                         r"\d{20,})\b", re.I),
    "unixdict": re.compile(r"unixdict", re.I),
    "files": re.compile(r"\b(file|directory|folder)s?\b", re.I),
    "random": re.compile(r"\brandom", re.I),
    "time": re.compile(r"\b(date|calendar|time of day|current time|day of the week)\b", re.I),
    "strings": re.compile(r"\b(string|text|word|character|letter)s?\b", re.I),
}


def slug(title):
    return re.sub(r"[^A-Za-z0-9._-]+", "_", title).strip("_.")  # no trailing dot (Windows)


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def sections(wiki):
    """Split the wikitext into (description, [(language, text), ...])."""
    ms = list(HEADER.finditer(wiki))
    desc = wiki[: ms[0].start()] if ms else wiki
    out = []
    for i, m in enumerate(ms):
        end = ms[i + 1].start() if i + 1 < len(ms) else len(wiki)
        out.append((m.group(1).strip(), wiki[m.end(): end]))
    return desc, out


def main():
    cache, testdata = sys.argv[1], sys.argv[2]
    idx = json.load(open(os.path.join(cache, "tasks.json"), encoding="utf-8"))
    tasks = sorted(set(idx["programming_tasks"]))
    root = os.path.join(testdata, "corpus", "rosetta")
    rows = []
    missing = 0
    for t in tasks:
        s = slug(t)
        f = os.path.join(cache, "wiki", s + ".wiki")
        if not os.path.exists(f):
            missing += 1
            continue
        wiki = open(f, encoding="utf-8").read()
        desc, secs = sections(wiki)
        d = os.path.join(root, s)
        url = "https://rosettacode.org/wiki/" + t.replace(" ", "_")
        write(os.path.join(d, "task.txt"), f"{t}\n{url}\n")
        write(os.path.join(d, "description.wiki"), desc.strip() + "\n")
        outputs = 0
        for k, p in enumerate(PRE.findall(desc), 1):
            write(os.path.join(d, "expected", f"task-{k}.txt"), html.unescape(p).strip("\n") + "\n")
            outputs += 1
        seen = {}
        for lang, text in secs:
            if lang not in REF_LANGS:
                continue
            n = seen.get(lang, 0)
            for p in PRE.findall(text):
                n += 1
                write(os.path.join(d, "expected", f"{slug(lang)}-{n}.txt"),
                      html.unescape(p).strip("\n") + "\n")
                outputs += 1
            seen[lang] = n
            if lang == "JOVIAL":
                for k, c in enumerate(CODE.findall(text), 1):
                    write(os.path.join(d, "jovial", f"prog{k}.jov"), c[2].strip("\n") + "\n")
        clu_dir = os.path.join(d, "clu")
        clu_cases = 0
        if os.path.isdir(clu_dir):
            for setname in os.listdir(clu_dir):
                clu_cases += len(os.listdir(os.path.join(clu_dir, setname)))
        text = t + "\n" + desc
        needs = [k for k, rx in NEEDS.items() if rx.search(text)]
        if clu_cases:
            for prog in os.scandir(clu_dir):
                for case in os.scandir(prog.path):
                    so = os.path.join(case.path, "stdout.txt")
                    if os.path.exists(so) and re.search(r"\d{20,}", open(so, encoding="utf-8",
                                                                         errors="replace").read()):
                        if "bignum" not in needs:
                            needs.append("bignum")
        heavy = [n for n in needs if n not in ("strings",)]
        if OUT_OF_SCOPE.search(t + "\n" + desc[:1500]):
            tier = "X"
        elif clu_cases and not heavy:
            tier = "A"
        elif clu_cases:
            tier = "B"
        else:
            tier = "C"
        rows.append([t, s, url, str(clu_cases), str(outputs), ",".join(needs), tier, ""])
    with open(os.path.join(root, "tasks.tsv"), "w", encoding="utf-8", newline="\n") as f:
        f.write("task\tslug\turl\tclu_cases\toutputs\tneeds\ttier\tnote\n")
        for r in rows:
            f.write("\t".join(x.replace("\t", " ") for x in r) + "\n")
    tiers = {}
    for r in rows:
        tiers[r[6]] = tiers.get(r[6], 0) + 1
    print(f"{len(rows)} tasks, {missing} not in the cache, tiers {dict(sorted(tiers.items()))}")


if __name__ == "__main__":
    main()
