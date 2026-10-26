"""Package qualification rejects incomplete or substituted artifacts."""
import importlib.util
from pathlib import Path
import tempfile
import unittest
import zipfile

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

if __name__ == '__main__': unittest.main()
