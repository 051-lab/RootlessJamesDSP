#!/usr/bin/env python3
"""Host lifetime-gate checks; does not claim JNI or Android execution."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile

parser = argparse.ArgumentParser()
parser.add_argument('--output', type=Path, required=True)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
root = Path(__file__).resolve().parents[2]
include = root / 'app/src/main/cpp/libjamesdsp-wrapper'
source = root / 'tests/native/android_session_test.cpp'
env = dict(os.environ, ASAN_OPTIONS='detect_leaks=1:halt_on_error=1',
           UBSAN_OPTIONS='halt_on_error=1:print_stacktrace=1')
results = []
for name, defines in [('debug', []), ('ndebug', ['-DNDEBUG', '-O2'])]:
    binary = args.output / name
    command = ['c++', '-std=c++17', '-pthread', '-fsanitize=address,undefined',
               '-fno-sanitize-recover=all', '-fno-omit-frame-pointer',
               *defines, '-I', str(include), str(source), '-o', str(binary)]
    with (args.output / (name + '.log')).open('w') as log:
        subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, check=True)
        subprocess.run([str(binary)], env=env, stdout=log,
                       stderr=subprocess.STDOUT, check=True, timeout=30)
    results.append({'name': name, 'status': 'pass'})
# Prove the close rejection assertion remains effective under NDEBUG. This
# mutation exists only in a temporary header, never in production source.
with tempfile.TemporaryDirectory(prefix='jdsp-admission-negative-') as temporary:
    mutated = Path(temporary)
    header = (include / 'SessionAdmission.h').read_text()
    needle = 'state_.fetch_or(closed, std::memory_order_acq_rel);'
    assert header.count(needle) == 1
    (mutated / 'SessionAdmission.h').write_text(header.replace(needle, '(void)0;'))
    binary = args.output / 'close-negative'
    with (args.output / 'close-negative.log').open('w') as log:
        subprocess.run(['c++', '-std=c++17', '-pthread', '-DNDEBUG', '-O2',
                        '-I', str(mutated), str(source), '-o', str(binary)],
                       stdout=log, stderr=subprocess.STDOUT, check=True)
        result = subprocess.run([str(binary)], stdout=log,
                                stderr=subprocess.STDOUT, timeout=30)
    text = (args.output / 'close-negative.log').read_text()
    assert result.returncode != 0 and 'FAIL' in text and '!first.tryEnter()' in text
    results.append({'name': 'close-negative', 'status': 'expected-failure'})
(args.output / 'summary.json').write_text(json.dumps(
    {'status': 'pass', 'scope': 'host session admission only', 'runs': results}, indent=2) + '\n')
print('Host session admission: Debug, NDEBUG, effective close negative PASS')
