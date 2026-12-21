#!/usr/bin/env python3
"""Fetch the wikitext of all Rosetta Code programming tasks into a local cache.

Usage:  fetch_rosetta.py <cachedir> [--delay SECONDS] [--limit N]

Layout of the cache (outside the repository; extract_rosetta.py reads it):
    <cachedir>/tasks.json               titles of Category:Programming_Tasks and Category:JOVIAL
    <cachedir>/wiki/<slug>.wiki         raw wikitext of a page
    <cachedir>/fetch.log                one line per page

The fetch is resumable: pages already in the cache are not fetched again. Requests are
throttled (default: one per 1.5 seconds) and use a generic User-Agent.
Pattern: the CLU harness script ~/clu/scripts/fetch_rosetta.py.
"""
import json
import os
import re
import sys
import time
import urllib.parse
import urllib.request

API = "https://rosettacode.org/w/api.php"
RAW = "https://rosettacode.org/w/index.php?action=raw&title="
UA = "j73-corpus-fetch/0.1 (research script; throttled)"


def get(url, tries=4):
    for i in range(tries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.read().decode("utf-8")
        except Exception:  # noqa: BLE001
            if i == tries - 1:
                raise
            time.sleep(5 * (i + 1))


def category_members(cat):
    titles, cont = [], {}
    while True:
        q = {"action": "query", "list": "categorymembers", "cmtitle": cat,
             "cmlimit": "500", "cmnamespace": "0", "format": "json", **cont}
        d = json.loads(get(API + "?" + urllib.parse.urlencode(q)))
        titles += [m["title"] for m in d["query"]["categorymembers"]]
        if "continue" not in d:
            return titles
        cont = d["continue"]


def slug(title):
    return re.sub(r"[^A-Za-z0-9._-]+", "_", title).strip("_.")  # no trailing dot (Windows)


def main():
    out = sys.argv[1]
    delay = float(sys.argv[sys.argv.index("--delay") + 1]) if "--delay" in sys.argv else 1.5
    limit = int(sys.argv[sys.argv.index("--limit") + 1]) if "--limit" in sys.argv else None
    os.makedirs(os.path.join(out, "wiki"), exist_ok=True)
    idx_file = os.path.join(out, "tasks.json")
    if os.path.exists(idx_file):
        idx = json.load(open(idx_file, encoding="utf-8"))
    else:
        idx = {"fetched": time.strftime("%Y-%m-%dT%H:%MZ", time.gmtime()),
               "programming_tasks": category_members("Category:Programming_Tasks"),
               "jovial": category_members("Category:JOVIAL")}
        json.dump(idx, open(idx_file, "w", encoding="utf-8"), indent=1)
    titles = sorted(set(idx["programming_tasks"]) | set(idx["jovial"]) | {"JOVIAL"})
    if limit:
        titles = titles[:limit]
    print(f"{len(idx['programming_tasks'])} tasks, {len(idx['jovial'])} JOVIAL pages", flush=True)
    log = open(os.path.join(out, "fetch.log"), "a", encoding="utf-8")
    for i, t in enumerate(titles, 1):
        f = os.path.join(out, "wiki", slug(t) + ".wiki")
        if os.path.exists(f):
            continue
        try:
            wiki = get(RAW + urllib.parse.quote(t.replace(" ", "_")))
        except Exception as e:  # noqa: BLE001
            print(f"[{i}/{len(titles)}] ERROR {t}: {e}", file=log, flush=True)
            continue
        tmp = f + ".part"
        open(tmp, "w", encoding="utf-8").write(wiki)
        os.replace(tmp, f)
        print(f"[{i}/{len(titles)}] {t}: {len(wiki)} chars", file=log, flush=True)
        time.sleep(delay)
    print("DONE", flush=True)


if __name__ == "__main__":
    main()
