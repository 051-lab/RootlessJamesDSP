"""Qualification rejects unsafe compiler inputs and unqualified artifacts."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('qualification', ROOT / 'tools/qualify_android_adoption.py')
qualification = importlib.util.module_from_spec(spec)
spec.loader.exec_module(qualification)

class BuildBoundaryTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.core = self.root / 'core'
        self.files = [self.core / 'jdspController.c', self.core / 'Effects/eel2/nseel-compiler.c']
        for file in self.files:
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text('int example;\n')
        self.commands = [dict(directory=str(self.root), file=str(file),
            arguments=['clang', '-O2', '-fno-fast-math', '-ffp-contract=off', '-c', str(file)]) for file in self.files]

    def test_ordinary_production_sources_pass(self):
        result = qualification.check_compile_commands(self.commands, self.core)
        self.assertEqual(len(result), 2)

    def test_unsafe_flags_cannot_be_hidden_by_later_O2(self):
        for flag in ['-Ofast', '-ffast-math', '-ffinite-math-only', '-funsafe-math-optimizations']:
            with self.subTest(flag=flag):
                self.commands[0]['arguments'].insert(1, flag)
                with self.assertRaises(ValueError): qualification.check_compile_commands(self.commands, self.core)
                self.commands[0]['arguments'].remove(flag)

    def test_later_clang_fp_aliases_cannot_override_strict_options(self):
        for flag in ['-ffp-model=fast', '-ffp-model=aggressive', '-ffp-contract=fast',
                     '-fno-honor-nans', '-fno-honor-infinities', '-fapprox-func']:
            with self.subTest(flag=flag):
                self.commands[0]['arguments'].append(flag)
                with self.assertRaises(ValueError):
                    qualification.check_compile_commands(self.commands, self.core)
                self.commands[0]['arguments'].pop()

    def test_hooks_and_probes_are_not_ordinary(self):
        for flag in ['-DJDSP_TEST_HOOKS', '-DJDSP_ANDROID_TEST_PROBES=1']:
            with self.subTest(flag=flag):
                self.commands[0]['arguments'].insert(1, flag)
                with self.assertRaises(ValueError): qualification.check_compile_commands(self.commands, self.core)
                self.commands[0]['arguments'].remove(flag)
        for symbols in ['T LiveProgRuntimeSetRevisionForTests', 'T Java_package_JamesDspStateProbe_getSamplingState']:
            with self.assertRaises(ValueError): qualification.check_symbols(symbols)
        qualification.check_symbols('T JamesDSPSetSampleRate\nT LiveProgRuntimeCreate')

    def test_duplicate_interpreter_is_rejected(self):
        duplicate = self.root / 'second/nseel-compiler.c'
        duplicate.parent.mkdir(); duplicate.write_text('int other;')
        self.commands.append(dict(directory=str(self.root), file=str(duplicate),
            arguments=['clang', '-fno-fast-math', '-ffp-contract=off', '-c', str(duplicate)]))
        with self.assertRaises(ValueError): qualification.check_compile_commands(self.commands, self.core)

    def test_missing_source_or_strict_flags_is_rejected(self):
        with self.assertRaises(ValueError): qualification.check_compile_commands(self.commands[:-1], self.core)
        self.commands[0]['arguments'].remove('-fno-fast-math')
        with self.assertRaises(ValueError): qualification.check_compile_commands(self.commands, self.core)

    def test_missing_or_wrong_core_identity_is_rejected(self):
        for revision in ['', 'bf758241961be5871294b3172b05fb6134ed0cde', 'a577e4df2a30828da8c38bb8ada54bdbd894d09c', '8712ac70e97990630362ed394290f132dc0dca73']:
            with self.assertRaises(ValueError): qualification.check_core_identity(revision)
        qualification.check_core_identity('4cfbcb0dadfece8613618ab6719ca255eb70a992')

if __name__ == '__main__': unittest.main()
