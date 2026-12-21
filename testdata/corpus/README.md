# Corpus

## rosetta/

- `tasks.tsv`: all pages of
  [Category:Programming_Tasks](https://rosettacode.org/wiki/Category:Programming_Tasks) with a
  heuristic classification (`tier`, `needs`); see `scripts/extract_rosetta.py`.
- Per task (`<slug>/`):
  - `task.txt`: page title and URL
  - `description.wiki`: wikitext of the task description
  - `expected/`: `<pre>` output blocks of the description (`task-N.txt`) and of the sections
    of reference languages (`<Language>-N.txt`)
  - `jovial/`: code of the JOVIAL section, where the page has one
  - `clu/<set>/<prog>/`: golden cases of the CLU-jvm project (`scripts/import_clu_golden.py`):
    a CLU program with the output that the reference implementation PCLU produced
  - `a68/<name>/`: an ALGOL 68 solution as prepared by the a68j project (`src.a68`) with the
    standard output, standard error and exit status of a68j (`scripts/import_a68.py`)
- `clu-import.json`: origin and counts of the CLU import
- `a68-import.json`: origin and names of the ALGOL 68 import

The pages were fetched with `scripts/fetch_rosetta.py` into a cache outside the repository and
extracted with `scripts/extract_rosetta.py`; `tasks.json` in the cache records the date.

Content from Rosetta Code is available under the
[GNU Free Documentation License 1.3](https://www.gnu.org/licenses/fdl-1.3.html)
([`LICENSE-GFDL-1.3.txt`](LICENSE-GFDL-1.3.txt)) unless otherwise noted on the page. The authors are listed in the page histories on
rosettacode.org.

## data/

- `unixdict.txt`: the word list that many Rosetta Code tasks read from the current directory.
  Source: `https://web.archive.org/web/2023id_/http://wiki.puzzlers.org/pub/wordlists/unixdict.txt`,
  25104 lines, SHA-256
  `c3c2872e59c307d7e429a6a90c6d3be90746a36bee03389058d0214aa38973bc`.
