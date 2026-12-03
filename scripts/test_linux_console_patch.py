from pathlib import Path
import importlib.util
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).parent))
from linux_console_patch import patch_linux, ANCHOR, CALL
from build_original import replace_once, ROOT


class LinuxPatchTest(unittest.TestCase):
    def test_hook_is_unique_and_preserves_surrounding_source(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'a').mkdir()
            file = root / 'a/a.smali'
            file.write_text('BEFORE\n' + ANCHOR + '\nAFTER')
            patch_linux(root, replace_once)
            self.assertEqual(file.read_text().count(CALL), 1)
            self.assertIn('BEFORE\n', file.read_text())
            self.assertTrue(file.read_text().endswith('\nAFTER'))
            self.assertEqual(len(list(root.rglob('*.smali'))), 3)
            with self.assertRaises(RuntimeError):
                patch_linux(root, replace_once)

    def test_ui_glue_calls_only_original_compiled_controls(self):
        glue = (ROOT / 'scripts/smali/ConsoleUi.smali').read_text()
        for call in ['LD/S0;->a(', 'LD/e1;->b(', 'LD/e1;->i(', 'LD/Y1;->b(', 'Lm1/f2;->g(']:
            self.assertIn(call, glue)
        for token in ['Landroid/view/', 'Landroid/widget/', 'setContentView', 'TabRow']:
            self.assertNotIn(token, glue)
        self.assertIn('LS/m;->a:LS/m;', glue)
        self.assertIn('LG/d;->c(Ljava/lang/Object;LA1/c;LG/p;)V', glue)
        adapter = (ROOT / 'app/src/main/kotlin/dev/openport/harness/console/LinuxConsoleAdapter.kt').read_text()
        self.assertNotIn('import androidx.compose', adapter)
        self.assertNotIn('startActivity', adapter)


if __name__ == '__main__':
    unittest.main()
