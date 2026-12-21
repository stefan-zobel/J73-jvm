"""Benchmarks of the bytecode compiler (bench/micro).

Each kernel bench/micro/<name>/ has a J73 program src.jov, an equivalent Java program Ref.java and
size.txt with two problem sizes: one for the compiled program and Java, a small one for the
interpreter. The size is the program's first command line argument.

    python scripts/bench.py --check [KERNEL...]
        runs every variant at the small size and compares the outputs
    python scripts/bench.py [--runs N] [--variants ref,jvm] [--out FILE] [KERNEL...]
        runs the variants alternately, N times each (default 5), one JVM at a time, and prints the
        median times: the run time each program measures itself (without the start of the JVM, the
        front end and the compiler), the compile time and the wall-clock time of the process
    python scripts/bench.py --interp [--runs N] [KERNEL...]
        the interpreter against the compiled program, both at the small size
    python scripts/bench.py --goldens [--runs N]
        the golden programs of bench/golden-slow.txt in the interpreter and compiled, in one JVM
        (org.j73.bench.GoldenTimes; build the tests first: ./mvnw -o -q test-compile)

The JDK is the one JAVA_HOME names (scripts/env.sh sets it). Options for the JVMs are passed on
through JDK_JAVA_OPTIONS. Build first: ./mvnw -o -q compile
"""
import argparse
import os
import re
import statistics
import subprocess
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MICRO = os.path.join(ROOT, 'bench', 'micro')
CLASSES = os.path.join(ROOT, 'target', 'classes')
WORK = os.path.join(ROOT, 'target', 'bench')
PROFILE = os.path.join(ROOT, 'testdata', 'profiles', 'j73-32.properties')
TIMING = re.compile(r'(?:j73|ref)\.timing (?:compile ([0-9.]+) ms, )?run ([0-9.]+) ms')


def java_tool(name):
    home = os.environ.get('JAVA_HOME')
    exe = name + ('.exe' if os.name == 'nt' else '')
    return os.path.join(home, 'bin', exe) if home else exe


def kernels(selected):
    names = sorted(d for d in os.listdir(MICRO) if os.path.isdir(os.path.join(MICRO, d)))
    return [n for n in names if not selected or n in selected]


def sizes(kernel):
    with open(os.path.join(MICRO, kernel, 'size.txt'), encoding='utf-8') as f:
        big, small = f.read().split()
    return big, small


def compile_ref(kernel):
    out = os.path.join(WORK, kernel)
    os.makedirs(out, exist_ok=True)
    src = os.path.join(MICRO, kernel, 'Ref.java')
    cls = os.path.join(out, 'Ref.class')
    if not os.path.exists(cls) or os.path.getmtime(cls) < os.path.getmtime(src):
        subprocess.run([java_tool('javac'), '-d', out, src], check=True)
    return out


def command(variant, kernel, size):
    src = os.path.join(MICRO, kernel, 'src.jov')
    if variant == 'ref':
        return [java_tool('java'), '-cp', compile_ref(kernel), 'Ref', size]
    backend = 'jvm' if variant == 'jvm' else 'interp'
    return [java_tool('java'), '-Dj73.timing=true', '-cp', CLASSES, 'org.j73.cli.J73', 'run', '--profile', PROFILE,
            '--backend', backend, src, '--', size]


def run(variant, kernel, size):
    """Runs one variant once: (stdout, wall ms, run ms or None, compile ms or None)."""
    cmd = command(variant, kernel, size)
    t0 = time.perf_counter()
    p = subprocess.run(cmd, capture_output=True, text=True)
    wall = (time.perf_counter() - t0) * 1000
    if p.returncode != 0:
        raise SystemExit(f'{kernel} ({variant}) failed with status {p.returncode}:\n{p.stderr}')
    m = TIMING.search(p.stderr)
    run_ms = float(m.group(2)) if m else None
    compile_ms = float(m.group(1)) if m and m.group(1) else None
    return p.stdout, wall, run_ms, compile_ms


def check(names):
    bad = 0
    for k in names:
        _, small = sizes(k)
        outs = {v: run(v, k, small)[0] for v in ('interp', 'jvm', 'ref')}
        same = outs['interp'] == outs['jvm'] == outs['ref']
        bad += not same
        print(f'{k:10} {"ok" if same else "DIFFERENT"}  {outs["jvm"].strip()[:60]!r}')
        if not same:
            for v, o in outs.items():
                print(f'    {v:6} {o.strip()[:200]!r}')
    return bad


def bench(names, variants, runs, small):
    rows = []
    for k in names:
        big, little = sizes(k)
        size = little if small else big
        times = {v: [] for v in variants}
        outs = {}
        for _ in range(runs):
            for v in variants:
                out, wall, run_ms, compile_ms = run(v, k, size)
                outs[v] = out
                times[v].append((wall, run_ms, compile_ms))
        if len(set(outs.values())) != 1:
            print(f'warning: {k}: the variants print different results', file=sys.stderr)
        row = {'kernel': k, 'size': size}
        for v in variants:
            row[v] = {
                'wall': statistics.median(t[0] for t in times[v]),
                'run': statistics.median(t[1] for t in times[v]) if times[v][0][1] is not None else None,
                'compile': statistics.median(t[2] for t in times[v]) if times[v][0][2] is not None else None,
            }
        rows.append(row)
        print(format_row(row, variants), flush=True)
    return rows


def header(variants):
    cols = ['kernel', 'size']
    for v in variants:
        cols += [f'{v} run ms', f'{v} wall ms']
        if v != 'ref':
            cols.append(f'{v} compile ms')
    base, other = variants[0], variants[-1]
    if len(variants) > 1:
        cols.append(f'{other}/{base}')
    return '| ' + ' | '.join(cols) + ' |\n|' + '---|' * len(cols)


def format_row(row, variants):
    cells = [row['kernel'], row['size']]
    for v in variants:
        r = row[v]
        cells += [f'{r["run"]:.0f}' if r['run'] is not None else '-', f'{r["wall"]:.0f}']
        if v != 'ref':
            cells.append(f'{r["compile"]:.0f}' if r['compile'] is not None else '-')
    if len(variants) > 1:
        a, b = row[variants[0]]['run'], row[variants[-1]]['run']
        cells.append(f'{b / a:.2f}' if a and b else '-')
    return '| ' + ' | '.join(cells) + ' |'


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('kernels', nargs='*')
    ap.add_argument('--check', action='store_true')
    ap.add_argument('--interp', action='store_true')
    ap.add_argument('--goldens', action='store_true')
    ap.add_argument('--runs', type=int, default=5)
    ap.add_argument('--variants', default='ref,jvm')
    ap.add_argument('--out')
    a = ap.parse_args()
    if a.goldens:
        cp = os.pathsep.join([CLASSES, os.path.join(ROOT, 'target', 'test-classes')])
        sys.exit(subprocess.run([java_tool('java'), '-cp', cp, 'org.j73.bench.GoldenTimes', '--runs', str(a.runs),
                                 '--list', os.path.join(ROOT, 'bench', 'golden-slow.txt')], cwd=ROOT).returncode)
    names = kernels(a.kernels)
    if a.check:
        sys.exit(1 if check(names) else 0)
    variants = ['jvm', 'interp'] if a.interp else a.variants.split(',')
    print(header(variants))
    rows = bench(names, variants, a.runs, a.interp)
    if a.out:
        with open(a.out, 'w', encoding='utf-8', newline='\n') as f:
            f.write(header(variants) + '\n')
            for r in rows:
                f.write(format_row(r, variants) + '\n')


if __name__ == '__main__':
    main()
