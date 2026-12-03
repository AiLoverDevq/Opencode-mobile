#!/usr/bin/env python3
"""Resign unmodified original UI + supply test-only Kotlin runtime for AndroidX Test."""
import json
import os
from pathlib import Path
import zipfile
from build_original import ROOT, BUILD, APK_HASH, digest, dex_classes, run


def main():
    folder = BUILD / 'baseline'
    folder.mkdir(parents=True, exist_ok=True)
    original = ROOT / 'OpenCode-Mobile-0.8.0-release.apk'
    if digest(original.read_bytes()) != APK_HASH:
        raise RuntimeError('Unknown original APK')
    tools = Path(os.environ.get('ANDROID_HOME', '/opt/android')) / 'build-tools/35.0.0'
    key = Path.home() / '.android/debug.keystore'

    def sign(source, target):
        aligned = folder / ('aligned-' + target.name)
        run(tools / 'zipalign', '-f', '-p', '4', source, aligned)
        run(tools / 'apksigner', 'sign', '--ks', key, '--ks-pass', 'pass:android',
            '--key-pass', 'pass:android', '--out', target, aligned)
        run(tools / 'apksigner', 'verify', '--verbose', target)

    app = folder / 'original-debug.apk'
    sign(original, app)
    with zipfile.ZipFile(original) as source, zipfile.ZipFile(app) as baseline:
        protected = [n for n in source.namelist() if n in ('classes.dex', 'AndroidManifest.xml', 'resources.arsc')
                     or n.startswith(('assets/', 'res/', 'lib/'))]
        assert all(source.read(n) == baseline.read(n) for n in protected)
        proof = dict(original_apk_sha256=APK_HASH, baseline_apk_sha256=digest(app.read_bytes()),
                     original_dex_sha256=digest(source.read('classes.dex')),
                     baseline_dex_sha256=digest(baseline.read('classes.dex')),
                     unchanged_application_entries=len(protected), ui_code_changed=False,
                     signature='debug; differs from release')

    # AGP excludes the target app's Kotlin runtime from the test APK. The
    # untouched original has obfuscated Kotlin, so supply the stage DEX only
    # to this separate test APK. It never alters the baseline application.
    unsigned = folder / 'test-unsigned.apk'
    with zipfile.ZipFile(ROOT / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk') as test, \
            zipfile.ZipFile(ROOT / 'app/build/outputs/apk/debug/app-debug.apk') as stage, \
            zipfile.ZipFile(unsigned, 'w') as out:
        classes = set()
        dexes = []
        for source in [test, stage]:
            for name in source.namelist():
                if name.startswith('classes') and name.endswith('.dex'):
                    data = source.read(name)
                    current = dex_classes(data)
                    if current & classes:
                        raise RuntimeError('Duplicate baseline runner descriptors')
                    classes |= current
                    dexes.append(data)
        for info in test.infolist():
            if not info.filename.startswith(('classes', 'META-INF/')):
                out.writestr(info, test.read(info.filename))
        for index, data in enumerate(dexes):
            out.writestr('classes' + (str(index + 1) if index else '') + '.dex', data)
    sign(unsigned, folder / 'original-test.apk')
    (folder / 'provenance.json').write_text(json.dumps(proof, indent=2) + '\n')
    print(json.dumps(proof, indent=2))


if __name__ == '__main__':
    main()
