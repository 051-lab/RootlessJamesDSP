#!/usr/bin/env python3
"""Standalone coordinator JVM checks; does not qualify Android Gradle, JNI or APKs."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--kotlinc', type=Path, required=True)
parser.add_argument('--junit', type=Path, required=True)
parser.add_argument('--hamcrest', type=Path, required=True)
parser.add_argument('--output', type=Path, required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
output = args.output.resolve()
output.mkdir(parents=True, exist_ok=False)
report = {'status': 'running', 'scope': __doc__, 'commands': [], 'sha256': {}}

def run(command, timeout=120):
    log = output / f'command-{len(report["commands"])}.log'
    entry = {'argv': list(map(str, command)), 'log': str(log)}
    report['commands'].append(entry)
    with log.open('w') as handle:
        result = subprocess.run(command, cwd=root, stdout=handle, stderr=subprocess.STDOUT, timeout=timeout)
    entry['exit_code'] = result.returncode
    if result.returncode:
        raise RuntimeError(f'Command failed: {log}')

try:
    report['revision'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
    report['source_status'] = subprocess.check_output(['git', 'status', '--porcelain'], cwd=root, text=True).strip()
    sources = sorted((root / 'app/src/main/java/me/timschneeberger/rootlessjamesdsp/interop/liveprog').glob('*.kt'))
    sources += [root / 'app/src/test/java/me/timschneeberger/rootlessjamesdsp/interop/liveprog/LiveprogCoordinatorTest.kt']
    for path in sources + [args.junit, args.hamcrest]:
        report['sha256'][str(path)] = hashlib.sha256(path.read_bytes()).hexdigest()
    jar = output / 'coordinator-tests.jar'
    run([args.kotlinc, *sources, '-cp', args.junit, '-include-runtime', '-d', jar])
    classpath = ':'.join(map(str, [jar, args.junit, args.hamcrest]))
    for _ in range(20):
        run(['java', '-cp', classpath, 'org.junit.runner.JUnitCore',
             'me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogCoordinatorTest'], timeout=45)
    report['status'] = 'pass'
except (OSError, RuntimeError, subprocess.TimeoutExpired) as error:
    report.update(status='fail', error=str(error))
finally:
    (output / 'summary.json').write_text(json.dumps(report, indent=2) + '\n')
print(report['status'], report.get('error', ''))
raise SystemExit(report['status'] != 'pass')
