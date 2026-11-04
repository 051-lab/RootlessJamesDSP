"""Package qualification rejects incomplete or substituted artifacts."""
import importlib.util
from pathlib import Path
import tempfile
import unittest
import zipfile
from copy import deepcopy

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('qualification', ROOT / 'tools/qualify_android_adoption.py')
q = importlib.util.module_from_spec(spec)
spec.loader.exec_module(q)
LIBRARIES = ('libjamesdsp.so', 'libjamesdsp-wrapper.so', 'libjdspimprestoolbox.so', 'libcrashlytics-connector.so')

class ApkQualificationTest(unittest.TestCase):
    def test_all_configured_abis_and_libraries_required(self):
        with tempfile.TemporaryDirectory() as folder:
            apk = Path(folder) / 'candidate.apk'
            def write(abis, omit=''):
                with zipfile.ZipFile(apk, 'w') as archive:
                    for abi in abis:
                        for lib in LIBRARIES:
                            if lib != omit: archive.writestr(f'lib/{abi}/{lib}', b'fixture')
            write(q.ABIS)
            self.assertEqual(len(q.check_apk_libraries(apk, q.ABIS)), 16)
            write(q.ABIS[:-1])
            with self.assertRaises(ValueError): q.check_apk_libraries(apk, q.ABIS)
            write(q.ABIS, 'libjamesdsp-wrapper.so')
            with self.assertRaises(ValueError): q.check_apk_libraries(apk, q.ABIS)
            write(['arm64-v8a'])
            self.assertEqual(len(q.check_apk_libraries(apk, ['arm64-v8a'])), 4)

    def test_substitution_and_malformed_hash_are_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'artifact'; path.write_bytes(b'original')
            expected = q.hashlib.sha256(path.read_bytes()).hexdigest()
            q.check_artifact_hash(path, expected)
            path.write_bytes(b'substituted')
            with self.assertRaises(ValueError): q.check_artifact_hash(path, expected)
            for bad in ('', 'not-a-hash'):
                with self.assertRaises(ValueError): q.check_artifact_hash(path, bad)

    def test_package_identity_rejects_dirty_changed_or_wrong_candidates(self):
        identity = {'android_revision': 'a' * 40, 'source_status': '',
                    'core_revision': q.QUALIFIED_CORE, 'source_sha256': {'source.kt': 'b' * 64}}
        report = dict(identity, stage='apk', status='pass', application='RootlessJamesDSP',
                      android_execution=False)
        q.check_package_identity(report, identity)
        for field, bad in [('android_revision', 'c' * 40), ('source_status', ' M source.kt'),
                           ('core_revision', 'bad'), ('source_sha256', {}),
                           ('status', 'fail'), ('stage', 'native'),
                           ('application', 'RootlessJamesDSP-ViPER4Android-Edition'),
                           ('android_execution', True)]:
            changed = deepcopy(report); changed[field] = bad
            with self.subTest(field=field), self.assertRaises(ValueError):
                q.check_package_identity(changed, identity)
        with self.assertRaises(ValueError):
            q.check_package_identity(report, dict(identity, source_status=' M source.kt'))

if __name__ == '__main__': unittest.main()
