"""Qualification stages must not substitute host success for device evidence."""
import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('qualification', ROOT / 'tools/qualify_android_adoption.py')
q = importlib.util.module_from_spec(spec)
spec.loader.exec_module(q)


class QualificationStagesTest(unittest.TestCase):
    def test_explicit_reachable_serial_required(self):
        listing = 'List of devices attached\nphone device product:example\nother offline\n'
        self.assertEqual(q.require_device(listing, 'phone'), 'phone')
        for serial in ('', 'other', 'missing'):
            with self.subTest(serial=serial), self.assertRaises(ValueError):
                q.require_device(listing, serial)
        with self.assertRaises(ValueError):
            q.require_device('List of devices attached\nphone unauthorized\n', 'phone')

    def test_instrumentation_requires_positive_test_count_and_no_failure(self):
        q.check_instrumentation('INSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n')
        for text in ('', 'OK (0 tests)\nINSTRUMENTATION_CODE: -1',
                     'FAILURES!!!\nTests run: 1, Failures: 1',
                     'INSTRUMENTATION_FAILED: runner missing',
                     'OK (1 test)\nINSTRUMENTATION_CODE: 0',
                     'INSTRUMENTATION_STATUS_CODE: -2\nOK (1 test)\nINSTRUMENTATION_CODE: -1'):
            with self.subTest(text=text), self.assertRaises(ValueError):
                q.check_instrumentation(text)

    def test_device_discovery_without_serial_is_unexecuted_not_pass(self):
        with tempfile.TemporaryDirectory() as folder:
            with patch.object(q, 'source_identity', return_value={}), patch.object(q, 'execute', return_value='List of devices attached\nphone device\n') as execute:
                report = q.device(Path(folder) / 'out', '', False, None, None)
            self.assertEqual(report['status'], 'unexecuted')
            self.assertFalse(report['android_execution'])
            self.assertEqual(execute.call_count, 1)
            self.assertNotIn('install', str(execute.call_args))

    def test_discovery_timeout_is_retained_without_execution_or_fallback(self):
        with tempfile.TemporaryDirectory() as folder:
            with patch.object(q, 'source_identity', return_value={}), patch.object(q, 'execute', side_effect=subprocess.TimeoutExpired('adb', 20)) as execute:
                report = q.device(Path(folder) / 'out', 'phone', False, None, None)
            self.assertEqual(report['status'], 'unexecuted')
            self.assertIn('timed out', report['error'])
            self.assertFalse(report['android_execution'])
            self.assertEqual(execute.call_count, 1)

    def test_matching_installed_candidates_are_required_before_device_run(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            app, test = folder / 'app.apk', folder / 'test.apk'
            app.write_bytes(b'app'); test.write_bytes(b'test')
            calls = []
            def run(report, output, argv, **kwargs):
                calls.append(list(map(str, argv)))
                if 'devices' in argv: return 'List of devices attached\nphone device\n'
                if 'path' in argv: return 'package:/data/app/base.apk\n'
                if 'pull' in argv:
                    Path(argv[-1]).write_bytes(b'app' if 'app-installed' in str(argv[-1]) else b'test')
                    return ''
                return 'OK (1 test)\nINSTRUMENTATION_CODE: -1\n'
            with patch.object(q, 'source_identity', return_value={}), patch.object(q, 'execute', side_effect=run):
                report = q.device(folder / 'out', 'phone', True, app, test)
            self.assertEqual(report['status'], 'pass')
            self.assertTrue(report['android_execution'])
            self.assertTrue(all('install' not in argv and 'uninstall' not in argv for argv in calls))
            self.assertEqual(calls[-1][1:3], ['-s', 'phone'])
            self.assertIn('am', calls[-1])

    def test_mismatching_installed_apk_blocks_instrumentation(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder); app = folder / 'app.apk'; app.write_bytes(b'candidate')
            calls = []
            def run(report, output, argv, **kwargs):
                calls.append(argv)
                if 'devices' in argv: return 'phone device\n'
                if 'path' in argv: return 'package:/base.apk\n'
                Path(argv[-1]).write_bytes(b'wrong installed app')
                return ''
            with patch.object(q, 'source_identity', return_value={}), patch.object(q, 'execute', side_effect=run):
                report = q.device(folder / 'out', 'phone', True, app, app)
            self.assertEqual(report['status'], 'fail')
            self.assertFalse(report['android_execution'])
            self.assertFalse(any('am' in argv for argv in calls))

    def test_command_timeout_retains_log_and_failure(self):
        with tempfile.TemporaryDirectory() as folder:
            report = {'commands': []}
            with patch.object(q.subprocess, 'run', side_effect=subprocess.TimeoutExpired('adb', 20)):
                with self.assertRaises(subprocess.TimeoutExpired):
                    q.execute(report, Path(folder), ['adb', 'devices'], timeout=20)
            self.assertTrue(report['commands'][0]['timed_out'])
            self.assertIn('sha256', report['commands'][0])

    def test_native_source_change_during_run_cannot_qualify(self):
        with tempfile.TemporaryDirectory() as folder:
            identities = [{'core_revision': 'same', 'source_sha256': {'tests/native/scenario.cpp': digest}}
                          for digest in ('before', 'after')]
            with patch.object(q, 'source_identity', side_effect=identities), patch.object(q, 'execute', return_value='100% tests passed, 0 tests failed out of 65'):
                report = q.native('Debug', Path(folder) / 'out')
            self.assertEqual(report['status'], 'fail')
            self.assertIn('inputs changed', report['error'])

    def test_native_stage_selects_mode_fatal_sanitizers_and_full_suite(self):
        with tempfile.TemporaryDirectory() as folder:
            calls = []
            def run(report, output, argv, **kwargs):
                calls.append((argv, kwargs))
                return '100% tests passed, 0 tests failed out of 65' if argv[0] == 'ctest' else ''
            with patch.object(q, 'source_identity', return_value={}), patch.object(q, 'execute', side_effect=run):
                report = q.native('Release', Path(folder) / 'out')
            self.assertEqual(report['status'], 'pass')
            self.assertFalse(report['android_execution'])
            self.assertIn('-DCMAKE_BUILD_TYPE=Release', calls[0][0])
            self.assertIn('-DJDSP_ENABLE_SANITIZERS=ON', calls[0][0])
            self.assertIn('--timeout', calls[-1][0])
            self.assertEqual(calls[-1][1]['env']['ASAN_OPTIONS'], 'detect_leaks=1:halt_on_error=1')


if __name__ == '__main__':
    unittest.main()
