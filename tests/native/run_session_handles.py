#!/usr/bin/env python3
"""Host stable-handle checks; does not claim JNI or Android execution."""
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
source = root / 'tests/native/session_handles_test.cpp'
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
# Prove the retirement drain assertion remains effective under NDEBUG. This
# mutation exists only in a temporary header, never in production source.
with tempfile.TemporaryDirectory(prefix='jdsp-handles-negative-') as temporary:
    mutated = Path(temporary)
    header = (include / 'SessionHandles.h').read_text()
    needle = 'void drain() {while(callers.load(std::memory_order_acquire))std::this_thread::yield();}'
    assert header.count(needle) == 1
    (mutated / 'SessionHandles.h').write_text(header.replace(needle, 'void drain() {}'))
    binary = args.output / 'drain-negative'
    with (args.output / 'drain-negative.log').open('w') as log:
        subprocess.run(['c++', '-std=c++17', '-pthread', '-DNDEBUG', '-O2',
                        '-I', str(mutated), str(source), '-o', str(binary)],
                       stdout=log, stderr=subprocess.STDOUT, check=True)
        result = subprocess.run([str(binary)], stdout=log,
                                stderr=subprocess.STDOUT, timeout=30)
    text = (args.output / 'drain-negative.log').read_text()
    assert result.returncode != 0 and 'FAIL' in text and 'future_status::timeout' in text
    results.append({'name': 'drain-negative', 'status': 'expected-failure'})
(args.output / 'summary.json').write_text(json.dumps(
    {'status': 'pass', 'scope': 'host stable handles only', 'runs': results}, indent=2) + '\n')
print('Host handles: Debug, NDEBUG, effective drain negative PASS')
