#!/usr/bin/env python3
"""Qualify NDK builds, native host scenarios, or explicitly selected Android tests."""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import shutil
import zipfile

ROOT = Path(__file__).resolve().parents[1]
CORE_REPO = ROOT / 'app/src/main/cpp/libjamesdsp'
CORE = CORE_REPO / 'Main/libjamesdsp/jni/jamesdsp/jdsp'
QUALIFIED_CORE = '4cfbcb0dadfece8613618ab6719ca255eb70a992'
UNSAFE = {'-Ofast', '-ffast-math', '-ffinite-math-only', '-funsafe-math-optimizations',
          '-fassociative-math', '-freciprocal-math', '-fno-signed-zeros',
          '-fno-honor-nans', '-fno-honor-infinities', '-fapprox-func'}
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
        if any(arg in UNSAFE or (arg.startswith('-ffp-model=') and arg != '-ffp-model=strict')
                 or (arg.startswith('-ffp-contract=') and arg != '-ffp-contract=off')
                 or arg.startswith(('-DJDSP_TEST_HOOKS', '-DJDSP_ANDROID_TEST_PROBES',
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


def check_artifact_hash(path, expected):
    if not re.fullmatch(r'[0-9a-f]{64}', expected):
        raise ValueError('invalid expected SHA256')
    if hashlib.sha256(Path(path).read_bytes()).hexdigest() != expected:
        raise ValueError(f'artifact SHA256 mismatch: {path}')


def check_apk_libraries(apk, expected_abis):
    libraries = {'libjamesdsp.so', 'libjamesdsp-wrapper.so',
                 'libjdspimprestoolbox.so', 'libcrashlytics-connector.so'}
    expected = {f'lib/{abi}/{name}' for abi in expected_abis for name in libraries}
    if not expected:
        raise ValueError('no expected ABI inventory')
    with zipfile.ZipFile(apk) as archive:
        actual = [name for name in archive.namelist() if name.startswith('lib/') and name.endswith('.so')]
        if set(actual) != expected or len(actual) != len(expected):
            raise ValueError('APK native ABI/library inventory mismatch or duplicate')
    return sorted(actual)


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


def source_identity():
    """Keep exact tracked inputs, including uncommitted runner/test changes."""
    def git(*args, cwd=ROOT):
        return subprocess.check_output(['git', *args], cwd=cwd, timeout=20).decode().strip()
    revision = git('rev-parse', 'HEAD', cwd=CORE_REPO)
    check_core_identity(revision)
    if git('status', '--porcelain', cwd=CORE_REPO):
        raise ValueError('dirty core cannot qualify')
    files = subprocess.check_output(['git', 'ls-files', '-z'], cwd=ROOT, timeout=20).decode().split('\0')
    inputs = {}
    for name in files:
        path = ROOT / name
        if path.is_file() and (name.startswith(('tools/', 'tests/', 'app/src/')) or name.endswith(('.gradle', '.gradle.kts'))):
            inputs[name] = hashlib.sha256(path.read_bytes()).hexdigest()
    return {'android_revision': git('rev-parse', 'HEAD'), 'source_status': git('status', '--porcelain'),
            'core_revision': revision, 'source_sha256': inputs}


def execute(report, output, argv, timeout=600, env=None):
    """Record timeout/failure and its output before raising; never silently retry."""
    index = len(report['commands'])
    log = output / f'command-{index}.log'
    entry = {'argv': list(map(str, argv)), 'log': str(log), 'timeout_seconds': timeout}
    report['commands'].append(entry)
    try:
        with log.open('w') as handle:
            result = subprocess.run(entry['argv'], cwd=ROOT, env=env, stdout=handle,
                                    stderr=subprocess.STDOUT, timeout=timeout)
        entry['exit_code'] = result.returncode
    except subprocess.TimeoutExpired:
        entry['timed_out'] = True
        raise
    finally:
        if log.exists():
            entry['sha256'] = hashlib.sha256(log.read_bytes()).hexdigest()
    if result.returncode:
        raise ValueError(f'command failed ({result.returncode}); inspect {log}')
    return log.read_text()


def finish_report(output, report):
    (output / 'summary.json').write_text(json.dumps(report, indent=2) + '\n')
    return report


def native(mode, output):
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=False)
    report = {'stage': 'native', 'mode': mode, 'status': 'running', 'commands': [],
              'android_execution': False, 'coverage': 'host production session/JNI fixture/shared core; no Android VM'}
    try:
        report.update(source_identity())
        env = dict(os.environ, ASAN_OPTIONS='detect_leaks=1:halt_on_error=1',
                   UBSAN_OPTIONS='halt_on_error=1:print_stacktrace=1')
        folder = output / 'build'
        execute(report, output, ['cmake', '-S', ROOT / 'tests/native', '-B', folder,
                                 '-DCMAKE_BUILD_TYPE=' + mode, '-DCMAKE_EXPORT_COMPILE_COMMANDS=ON',
                                 '-DJDSP_ENABLE_SANITIZERS=ON'], env=env)
        execute(report, output, ['cmake', '--build', folder, '--parallel', '4'], env=env)
        result = execute(report, output, ['ctest', '--test-dir', folder, '--output-on-failure',
                                         '--timeout', '60', '--no-tests=error'], env=env)
        if not re.search(r'100% tests passed, 0 tests failed out of [1-9]\d*', result):
            raise ValueError('missing positive full-suite result')
        report['binaries'] = [{'path': str(path), 'sha256': hashlib.sha256(path.read_bytes()).hexdigest()}
                              for path in sorted(folder.glob('android_*')) if path.is_file() and os.access(path, os.X_OK)]
        final_identity = source_identity()
        def native_inputs(identity):
            return (identity.get('core_revision'),
                    {name: digest for name, digest in identity.get('source_sha256', {}).items()
                     if name.startswith(('tests/native/', 'app/src/main/cpp/', 'tools/'))})
        if native_inputs(report) != native_inputs(final_identity):
            raise ValueError('native inputs changed during qualification')
        report['inputs_unchanged'] = True
        report['status'] = 'pass'
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        report.update(status='fail', error=str(error))
    return finish_report(output, report)


def require_device(listing, serial):
    if not serial:
        raise ValueError('explicit --serial required; discovery does not select a device')
    matches = [line.split() for line in listing.splitlines() if line.split() and line.split()[0] == serial]
    if len(matches) != 1 or len(matches[0]) < 2 or matches[0][1] != 'device':
        raise ValueError(f'explicit device {serial!r} is not uniquely reachable/authorized')
    return serial


def check_instrumentation(text):
    if (not re.search(r'\bOK \([1-9]\d* tests?\)', text)
            or not re.search(r'^INSTRUMENTATION_CODE: -1\s*$', text, re.M)
            or re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_STATUS_CODE: -[12]\b', text)):
        raise ValueError('instrumentation did not report a positive, successful test run')


def device(output, serial, run_instrumentation, app_apk, test_apk):
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=False)
    report = {'stage': 'device', 'status': 'unexecuted', 'commands': [], 'serial': serial,
              'android_execution': False, 'coverage': 'device discovery only until explicitly requested instrumentation'}
    try:
        report.update(source_identity())
        sdk = Path(os.environ.get('ANDROID_SDK_ROOT', str(Path.home() / 'Android/Sdk')))
        adb = sdk / 'platform-tools/adb'
        listing = execute(report, output, [adb, 'devices', '-l'], timeout=20)
        require_device(listing, serial)
        if not run_instrumentation:
            report['reason'] = 'device reachable; instrumentation not requested; no installation performed'
            return finish_report(output, report)
        # Verify the installed packages against caller-supplied candidate artifacts.
        # No install, uninstall, force-stop or audio routing command is issued here.
        for package, expected, label in (
                ('me.timschneeberger.rootlessjamesdsp.rjdsp.debug', app_apk, 'app'),
                ('me.timschneeberger.rootlessjamesdsp.rjdsp.debug.test', test_apk, 'test')):
            if expected is None or not Path(expected).is_file():
                raise ValueError('instrumentation requires existing --app-apk and --test-apk candidate files')
            paths = execute(report, output, [adb, '-s', serial, 'shell', 'pm', 'path', package], timeout=20)
            paths = [line.removeprefix('package:').strip() for line in paths.splitlines() if line.startswith('package:')]
            if len(paths) != 1:
                raise ValueError(f'{package}: require one installed APK matching the supplied candidate')
            pulled = output / (label + '-installed.apk')
            execute(report, output, [adb, '-s', serial, 'pull', paths[0], pulled], timeout=60)
            digest = hashlib.sha256(Path(expected).read_bytes()).hexdigest()
            if hashlib.sha256(pulled.read_bytes()).hexdigest() != digest:
                raise ValueError(f'{package}: installed APK differs from supplied candidate')
            report[label + '_apk_sha256'] = digest
        report['android_execution'] = True
        report['coverage'] = 'owned worker/JNI instrumented lifecycle; no service capture or listening claim'
        result = execute(report, output, [adb, '-s', serial, 'shell', 'am', 'instrument', '-w', '-r',
                         '-e', 'class', 'me.timschneeberger.rootlessjamesdsp.liveprog.LiveProgRuntimeInstrumentedTest',
                         'me.timschneeberger.rootlessjamesdsp.rjdsp.debug.test/androidx.test.runner.AndroidJUnitRunner'], timeout=300)
        check_instrumentation(result)
        report['status'] = 'pass'
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        report.update(status='fail' if run_instrumentation else 'unexecuted', error=str(error))
    return finish_report(output, report)


def check_package_identity(report, identity):
    if (report.get('stage') != 'apk' or report.get('status') != 'pass'
            or report.get('application') != 'RootlessJamesDSP'
            or report.get('android_execution') is not False):
        raise ValueError('not a successful normal RootlessJamesDSP package report')
    for field in ('android_revision', 'core_revision', 'source_sha256'):
        if not report.get(field) or report[field] != identity.get(field):
            raise ValueError(f'package candidate mismatch: {field}')
    check_core_identity(report['core_revision'])
    if report.get('source_status') != '' or identity.get('source_status') != '':
        raise ValueError('package qualification requires a clean candidate')


def artifact(path):
    path = Path(path).resolve()
    return {'path': str(path), 'sha256': hashlib.sha256(path.read_bytes()).hexdigest()}


def inspect_packages(mode, output, report, sdk):
    """Archive actual Gradle outputs and their native compilation evidence."""
    lower = mode.lower()
    folder = ROOT / 'app/build/outputs/apk/rootlessFdroid' / lower
    destination = output / lower
    destination.mkdir()
    metadata_path = folder / 'output-metadata.json'
    metadata = json.loads(metadata_path.read_text())
    expected_id = ('me.timschneeberger.rootlessjamesdsp.rjdsp.debug' if mode == 'Debug'
                   else 'me.timschneeberger.rootlessjamesdsp')
    if metadata['applicationId'] != expected_id:
        raise ValueError('unexpected package application ID')
    result = {'mode': mode, 'application_id': expected_id, 'apks': [], 'native': [], 'caches': []}
    signer = sorted(sdk.glob('build-tools/*/apksigner'))[-1]
    aapt = signer.parent / 'aapt'
    nm = sdk / 'ndk/27.0.12077973/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm'
    seen = set()
    for entry in metadata['elements']:
        filters = entry['filters']
        if filters and (len(filters) != 1 or filters[0]['filterType'] != 'ABI'):
            raise ValueError('unexpected APK filters')
        abi = filters[0]['value'] if filters else 'universal'
        if abi not in (*ABIS, 'universal') or abi in seen:
            raise ValueError('duplicate or unexpected APK ABI')
        seen.add(abi)
        name = entry['outputFile']
        if Path(name).name != name:
            raise ValueError('APK output must be a basename')
        source = folder / name
        apk = destination / name
        shutil.copy2(source, apk)
        check_artifact_hash(apk, artifact(source)['sha256'])
        check_apk_libraries(apk, ABIS if abi == 'universal' else [abi])
        badging = execute(report, output, [aapt, 'dump', 'badging', apk], timeout=60)
        package = re.search(r"package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", badging)
        if not package or package.groups() != (expected_id, str(entry['versionCode']), entry['versionName']):
            raise ValueError('APK manifest differs from Gradle metadata')
        signature_command = len(report['commands'])
        signature = 'signed'
        try:
            execute(report, output, [signer, 'verify', '--verbose', apk], timeout=60)
        except ValueError:
            command = report['commands'][-1]
            text = Path(command['log']).read_text()
            if mode != 'Release' or command['exit_code'] != 1 or 'ERROR: Missing META-INF/MANIFEST.MF' not in text:
                raise
            signature = 'unsigned'
        result['apks'].append(dict(artifact(apk), abi=abi, signature=signature,
                                  installable=signature == 'signed', signature_command=signature_command,
                                  version_code=entry['versionCode'], version_name=entry['versionName']))
    if seen != {*ABIS, 'universal'}:
        raise ValueError('missing ABI or universal APK')
    universal = next(Path(a['path']) for a in result['apks'] if a['abi'] == 'universal')
    with zipfile.ZipFile(universal) as archive:
        for name in check_apk_libraries(universal, ABIS):
            binary = destination / name
            binary.parent.mkdir(parents=True, exist_ok=True)
            binary.write_bytes(archive.read(name))
            symbols = execute(report, output, [nm, '-D', '--defined-only', binary], timeout=60)
            check_symbols(symbols)
            if binary.name == 'libjamesdsp-wrapper.so' and 'Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_tryDarwinHandoff' not in symbols:
                raise ValueError('required handoff JNI export missing')
            result['native'].append(dict(artifact(binary), member=name))
    cmake_mode = 'Debug' if mode == 'Debug' else 'RelWithDebInfo'
    caches = list(ROOT.glob('app/.cxx/' + cmake_mode + '/*/*/CMakeCache.txt'))
    if len(caches) != len(ABIS) or {p.parent.name for p in caches} != set(ABIS):
        raise ValueError('native cache ABI inventory ambiguous or incomplete')
    for cache in caches:
        if 'JDSP_ANDROID_TEST_PROBES:BOOL=OFF' not in cache.read_text():
            raise ValueError('ordinary native probes not OFF')
        commands = cache.parent / 'compile_commands.json'
        sources = check_compile_commands(json.loads(commands.read_text()), CORE)
        saved = destination / 'native-inputs' / cache.parent.name
        saved.mkdir(parents=True)
        shutil.copy2(cache, saved / cache.name)
        shutil.copy2(commands, saved / commands.name)
        result['caches'].append({'abi': cache.parent.name, 'cache': artifact(saved / cache.name),
                                 'compile_commands': artifact(saved / commands.name), 'compiled_sources': sources})
    generated = list((ROOT / 'app/build/generated/source/buildConfig/rootlessFdroid' / lower).rglob('BuildConfig.java'))
    if len(generated) != 1 or report['android_revision'][:7] not in generated[0].read_text():
        raise ValueError('generated BuildConfig does not identify current candidate')
    shutil.copy2(generated[0], destination / 'BuildConfig.java')
    result['build_config'] = artifact(destination / 'BuildConfig.java')
    shutil.copy2(metadata_path, destination / metadata_path.name)
    result['metadata'] = artifact(destination / metadata_path.name)
    return result


def apk(output, allow_downloads=False):
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=False)
    report = {'stage': 'apk', 'status': 'running', 'application': 'RootlessJamesDSP',
              'android_execution': False, 'commands': [], 'packages': {},
              'scope': 'ordinary package inspection; device validation, release signing and final review tracked separately'}
    try:
        report.update(source_identity())
        if report['source_status']:
            raise ValueError('APK stage requires a clean committed candidate')
        sdk = Path(os.environ.get('ANDROID_SDK_ROOT', str(Path.home() / 'Android/Sdk')))
        command = [ROOT / 'gradlew', ':app:assembleRootlessFdroidDebug', ':app:assembleRootlessFdroidRelease', '--no-configuration-cache']
        env = dict(os.environ, ANDROID_HOME=str(sdk))
        try:
            execute(report, output, command + ['--offline'], env=env)
        except ValueError:
            if not allow_downloads:
                raise
            execute(report, output, command, env=env)
        for mode in ('Debug', 'Release'):
            report['packages'][mode] = inspect_packages(mode, output, report, sdk)
        report['status'] = 'pass'
        check_package_identity(report, source_identity())
    except (OSError, ValueError, IndexError, KeyError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        report.update(status='fail', error=str(error))
    return finish_report(output, report)


def verify_package_report(report, identity):
    check_package_identity(report, identity)
    if set(report.get('packages', {})) != {'Debug', 'Release'}:
        raise ValueError('both ordinary package modes required')
    allowed_unsigned = set()
    for mode, package in report['packages'].items():
        apks = package['apks']
        if len(apks) != 5 or {a['abi'] for a in apks} != {*ABIS, 'universal'}:
            raise ValueError('APK ABI inventory incomplete')
        if len(package['native']) != 16 or len(package['caches']) != 4:
            raise ValueError('native evidence inventory incomplete')
        if {c['abi'] for c in package['caches']} != set(ABIS):
            raise ValueError('native evidence ABI mismatch')
        for a in apks:
            check_artifact_hash(a['path'], a['sha256'])
            check_apk_libraries(a['path'], ABIS if a['abi'] == 'universal' else [a['abi']])
            if a['signature'] == 'unsigned' and mode == 'Release' and a['installable'] is False:
                allowed_unsigned.add(a['signature_command'])
            elif a['signature'] != 'signed' or a['installable'] is not True:
                raise ValueError('invalid signing state')
        for item in (package['build_config'], package['metadata'], *package['native']):
            check_artifact_hash(item['path'], item['sha256'])
        for cache in package['caches']:
            for item in (cache['cache'], cache['compile_commands']):
                check_artifact_hash(item['path'], item['sha256'])
            if 'JDSP_ANDROID_TEST_PROBES:BOOL=OFF' not in Path(cache['cache']['path']).read_text():
                raise ValueError('ordinary probes not OFF')
            check_compile_commands(json.loads(Path(cache['compile_commands']['path']).read_text()), CORE)
        universal = next(a for a in apks if a['abi'] == 'universal')
        with zipfile.ZipFile(universal['path']) as archive:
            for native in package['native']:
                if hashlib.sha256(archive.read(native['member'])).hexdigest() != native['sha256']:
                    raise ValueError('native evidence differs from packaged library')
            for a in apks:
                with zipfile.ZipFile(a['path']) as split:
                    for member in check_apk_libraries(a['path'], ABIS if a['abi'] == 'universal' else [a['abi']]):
                        if split.read(member) != archive.read(member):
                            raise ValueError('split APK library differs from universal')
    for i, command in enumerate(report['commands']):
        check_artifact_hash(command['log'], command['sha256'])
        if i in allowed_unsigned:
            if command.get('exit_code') != 1 or 'ERROR: Missing META-INF/MANIFEST.MF' not in Path(command['log']).read_text():
                raise ValueError('unsigned result evidence missing')
        elif command.get('exit_code') != 0:
            # Retain a failed offline attempt only when a successful online build followed.
            if '--offline' not in command['argv'] or not any('assembleRootlessFdroidRelease' in str(c['argv']) and '--offline' not in c['argv'] and c.get('exit_code') == 0 for c in report['commands'][i + 1:]):
                raise ValueError('unresolved command failure')


def verify(output, report_path):
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=False)
    result = {'stage': 'verify', 'status': 'running', 'android_execution': False}
    try:
        report = json.loads(Path(report_path).read_text())
        verify_package_report(report, source_identity())
        result.update(status='pass', report=artifact(report_path), android_revision=report['android_revision'],
                      application=report['application'], unsigned_release_count=sum(a['signature'] == 'unsigned' for a in report['packages']['Release']['apks']))
    except (OSError, ValueError, IndexError, KeyError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        result.update(status='fail', error=str(error))
    return finish_report(output, result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--stage', choices=['build', 'native', 'device', 'apk', 'verify'], required=True)
    parser.add_argument('--mode', choices=['Debug', 'Release'])
    parser.add_argument('--abi', choices=ABIS)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--serial', default='')
    parser.add_argument('--run-instrumentation', action='store_true')
    parser.add_argument('--app-apk', type=Path)
    parser.add_argument('--test-apk', type=Path)
    parser.add_argument('--allow-downloads', action='store_true')
    parser.add_argument('--report', type=Path)
    args = parser.parse_args()
    if args.stage in ('build', 'native') and not args.mode:
        parser.error('--mode is required for build/native')
    if args.stage == 'build' and not args.abi:
        parser.error('--abi is required for build')
    if args.stage == 'build':
        report = build(args.mode, args.abi, args.output)
    elif args.stage == 'native':
        report = native(args.mode, args.output)
    elif args.stage == 'apk':
        report = apk(args.output, args.allow_downloads)
    elif args.stage == 'verify':
        if not args.report:
            parser.error('--report is required for verify')
        report = verify(args.output, args.report)
    else:
        report = device(args.output, args.serial, args.run_instrumentation, args.app_apk, args.test_apk)
    print(report['status'], report.get('error', ''), flush=True)
    return int(report['status'] != 'pass')

if __name__ == '__main__':
    raise SystemExit(main())
