import importlib.util
from pathlib import Path
import tempfile
import unittest
from relocate_addon import rewrite

spec = importlib.util.spec_from_file_location('build_original', Path(__file__).with_name('build_original.py'))
build = importlib.util.module_from_spec(spec)
spec.loader.exec_module(build)


class BuildGuards(unittest.TestCase):
    def test_new_runtime_is_isolated_but_test_runner_keeps_its_entrypoint(self):
        source = 'Landroidx/test/runner/AndroidJUnitRunner; Landroidx/tracing/Trace; androidx.test.Registry androidx.activity.Activity'
        self.assertEqual(rewrite(source, instrumentation=True),
                         'Landroidx/test/runner/AndroidJUnitRunner; Lopenport/tracing/Trace; androidx.test.Registry openport.activity.Activity')
        self.assertIn('Lopenport/test/', rewrite(source))

    def test_authored_production_is_kotlin_without_probe_activity(self):
        self.assertEqual(list((build.ROOT / 'app/src/main').rglob('*.java')), [])
        source = '\n'.join(p.read_text() for p in (build.ROOT / 'app/src/main/kotlin').rglob('*.kt'))
        self.assertNotIn('ProbeActivity', source)
        self.assertIn('class WorkbenchActivity : ComponentActivity()', source)
        self.assertIn('setContent { OriginalTheme', source)

    def test_additive_resource_archive_is_complete_and_contains_no_code(self):
        import io
        import zipfile
        apk = build.ROOT / 'app/build/outputs/apk/debug/app-debug.apk'
        with zipfile.ZipFile(apk) as source, zipfile.ZipFile(io.BytesIO(build.resource_archive(apk))) as archive:
            expected = {n for n in source.namelist() if n in ('resources.arsc', 'AndroidManifest.xml') or n.startswith('res/')}
            self.assertEqual(set(archive.namelist()), expected)
            self.assertIn('resources.arsc', expected)
            self.assertTrue(any(n.startswith('res/') for n in expected))
            for name in expected:
                self.assertEqual(archive.read(name), source.read(name))
        context = (build.ROOT / 'app/src/main/kotlin/dev/openport/harness/HarnessResourceContext.kt').read_text()
        self.assertIn('getResourcesForApplication(info)', context)
        self.assertNotIn('addAssetPath', context)

    def test_original_apk_is_exact_input(self):
        self.assertEqual(build.digest((build.ROOT / 'OpenCode-Mobile-0.8.0-release.apk').read_bytes()), build.APK_HASH)

    def test_patch_requires_unique_anchor(self):
        with tempfile.TemporaryDirectory() as folder:
            p = Path(folder) / 'hook.smali'
            for source in ['missing', 'anchor anchor']:
                p.write_text(source)
                with self.assertRaises(RuntimeError):
                    build.replace_once(p, 'anchor', 'patched')
                self.assertEqual(p.read_text(), source)
            p.write_text('before anchor after')
            build.replace_once(p, 'anchor', 'patched')
            self.assertEqual(p.read_text(), 'before patched after')

    def test_dex_class_reader_reports_real_original_classes(self):
        import zipfile
        with zipfile.ZipFile(build.ROOT / 'OpenCode-Mobile-0.8.0-release.apk') as apk:
            names = build.dex_classes(apk.read('classes.dex'))
        self.assertIn('Ldev/openport/mobile/MainActivity;', names)
        self.assertIn('Lm1/d;', names)
        self.assertNotIn('Ldev/openport/harness/OriginalBridge;', names)
        self.assertEqual(len(names), 2807)

    def test_invalid_dex_rejected(self):
        with self.assertRaises(ValueError):
            build.dex_classes(b'not dex')


if __name__ == '__main__':
    unittest.main(verbosity=2)
