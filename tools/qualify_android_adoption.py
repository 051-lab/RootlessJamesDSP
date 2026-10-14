#!/usr/bin/env python3
"""Build and verify ordinary Android native libraries; no device execution."""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess

ROOT = Path(__file__).resolve().parents[1]
CORE_REPO = ROOT / 'app/src/main/cpp/libjamesdsp'
CORE = CORE_REPO / 'Main/libjamesdsp/jni/jamesdsp/jdsp'
QUALIFIED_CORE = 'bf758241961be5871294b3172b05fb6134ed0cde'
UNSAFE = {'-Ofast', '-ffast-math', '-ffinite-math-only', '-funsafe-math-optimizations',
          '-fassociative-math', '-freciprocal-math', '-fno-signed-zeros'}
ABIS = ('armeabi-v7a', 'arm64-v8a', 'x86', 'x86_64')


def check_core_identity(revision):
    if revision != QUALIFIED_CORE:
        raise ValueError(f'core is not the qualified candidate: {revision!r}')


def check_compile_commands(commands, core):
    core = Path(core).resolve()
    sources = []
    for command in commands:
        directory = Path(command['directory'])
        source = (directory / command['file']).resolve()
        args = command.get('arguments') or shlex.split(command['command'])
        if any(arg in UNSAFE or arg.startswith(('-DJDSP_TEST_HOOKS', '-DJDSP_ANDROID_TEST_PROBES',
                 '-D__FAST_MATH__', '-D__FINITE_MATH_ONLY__=1')) for arg in args):
            raise ValueError(f'unsafe or test-only compilation: {source}')
        if any(arg.startswith('@') for arg in args):
            raise ValueError('uninspected compiler response file')
        if not {'-fno-fast-math', '-ffp-contract=off'}.issubset(args):
            raise ValueError(f'strict floating point not established: {source}')
        if not source.is_file():
            raise ValueError(f'compiled source missing: {source}')
        sources.append(source)
    expected = {path.resolve() for path in core.rglob('*.c')}
    actual = [source for source in sources if source.is_relative_to(core)]
    counts = Counter(actual)
    if not expected or set(actual) != expected or any(n != 1 for n in counts.values()):
        raise ValueError('core compiled-source inventory mismatch or duplicate')
    if sum(source.name == 'nseel-compiler.c' for source in sources) != 1:
        raise ValueError('not exactly one interpreter compiler')
    return sorted(str(source) for source in sources)


def check_symbols(symbols):
    if re.search(r'ForTests|StateProbe_|JDSP_TEST_HOOKS|JDSP_ANDROID_TEST_PROBES', symbols):
        raise ValueError('test-only symbol in ordinary native library')


def build(mode, abi, output):
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=False)
    report = {'status': 'running', 'mode': mode, 'abi': abi, 'commands': [],
              'coverage': 'NDK compilation and binary inspection only; no Android execution'}
    def run(argv, cwd=None):
        n = len(report['commands'])
        stdout = output / f'command-{n}.stdout'
        stderr = output / f'command-{n}.stderr'
        with stdout.open('w') as out, stderr.open('w') as err:
            result = subprocess.run(list(map(str, argv)), cwd=cwd, stdout=out, stderr=err, timeout=600)
        report['commands'].append({'argv': list(map(str, argv)), 'exit_code': result.returncode,
                                   'stdout': str(stdout), 'stderr': str(stderr)})
        if result.returncode:
            raise ValueError(f'command failed ({result.returncode}); inspect {stderr}')
        return stdout.read_text()
    try:
        report['android_revision'] = run(['git', 'rev-parse', 'HEAD'], ROOT).strip()
        report['source_status'] = run(['git', 'status', '--porcelain'], ROOT).strip()
        report['core_revision'] = run(['git', 'rev-parse', 'HEAD'], CORE_REPO).strip()
        check_core_identity(report['core_revision'])
        if run(['git', 'status', '--porcelain'], CORE_REPO).strip():
            raise ValueError('dirty core cannot qualify')
        sdk = Path(os.environ.get('ANDROID_SDK_ROOT', str(Path.home() / 'Android/Sdk')))
        ndk = sdk / 'ndk/27.0.12077973'
        cmake = sdk / 'cmake/3.22.1/bin/cmake'
        ninja = sdk / 'cmake/3.22.1/bin/ninja'
        llvm = ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin'
        folder = output / 'build'
        run([cmake, '-S', ROOT / 'app/src/main/cpp', '-B', folder, '-G', 'Ninja',
             '-DCMAKE_MAKE_PROGRAM=' + str(ninja),
             '-DCMAKE_TOOLCHAIN_FILE=' + str(ndk / 'build/cmake/android.toolchain.cmake'),
             '-DANDROID_ABI=' + abi, '-DANDROID_PLATFORM=android-26',
             '-DCMAKE_BUILD_TYPE=' + mode, '-DCMAKE_EXPORT_COMPILE_COMMANDS=ON',
             '-DJDSP_ANDROID_TEST_PROBES=OFF',
             '-DCMAKE_C_FLAGS=-std=gnu11 -Wno-incompatible-pointer-types -Wno-implicit-int -Wno-implicit-function-declaration',
             '-DCMAKE_CXX_FLAGS=-DNO_CRASHLYTICS=1'])
        report['compiled_sources'] = check_compile_commands(json.loads((folder / 'compile_commands.json').read_text()), CORE)
        run([cmake, '--build', folder, '--parallel', '4'])
        report['binaries'] = []
        for name in ('jamesdsp', 'jamesdsp-wrapper', 'jdspimprestoolbox', 'crashlytics-connector'):
            binary = folder / ('lib' + name + '.so')
            symbols = run([llvm / 'llvm-nm', '--defined-only', binary])
            check_symbols(symbols)
            report['binaries'].append({'path': str(binary), 'sha256': hashlib.sha256(binary.read_bytes()).hexdigest()})
        report['status'] = 'pass'
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        report.update(status='fail', error=str(error))
    (output / 'summary.json').write_text(json.dumps(report, indent=2) + '\n')
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--stage', choices=['build'], required=True)
    parser.add_argument('--mode', choices=['Debug', 'Release'], required=True)
    parser.add_argument('--abi', choices=ABIS, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    report = build(args.mode, args.abi, args.output)
    print(report['status'], report.get('error', ''), flush=True)
    return int(report['status'] != 'pass')

if __name__ == '__main__':
    raise SystemExit(main())
