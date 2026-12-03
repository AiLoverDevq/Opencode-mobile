"""CI wrapper guards: AndroidJUnit can exit zero even when tests fail."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent.parent


class UiSmokeWrapperTest(unittest.TestCase):
    def check_case(self, mode, expected):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            binary = root / 'bin'
            binary.mkdir()
            adb = binary / 'adb'
            adb.write_text('''#!/usr/bin/env bash
case "$1" in
  logcat) echo "fake logcat" ;;
  pull) echo "collected" > build/ui-smoke/pulled.txt ;;
  shell)
    case "$SMOKE_TEST_MODE" in
      fail) echo "FAILURES!!!" ;;
      adb-error) exit 31 ;;
      *) echo "OK (1 test)" ;;
    esac ;;
esac
''')
            timeout = binary / 'timeout'
            timeout.write_text('''#!/usr/bin/env bash
if [ "$SMOKE_TEST_MODE" = "timeout" ]; then exit 124; fi
shift 2
exec "$@"
''')
            for path in [adb, timeout]:
                path.chmod(0o755)
            result = subprocess.run(
                ['bash', str(ROOT / 'scripts/run_ui_smoke.sh')], cwd=root,
                env={**os.environ, 'PATH': str(binary) + os.pathsep + os.environ['PATH'],
                     'SMOKE_TEST_MODE': mode}, capture_output=True, text=True)
            self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
            self.assertTrue((root / 'build/ui-smoke/logcat.txt').is_file())
            self.assertTrue((root / 'build/ui-smoke/pulled.txt').is_file())

    def test_success_collects_diagnostics(self):
        self.check_case('success', 0)

    def test_junit_failure_is_not_hidden_by_zero_adb_exit(self):
        self.check_case('fail', 1)

    def test_adb_error_survives_tee_and_diagnostic_collection(self):
        self.check_case('adb-error', 31)

    def test_timeout_is_preserved(self):
        self.check_case('timeout', 124)


if __name__ == '__main__':
    unittest.main()
