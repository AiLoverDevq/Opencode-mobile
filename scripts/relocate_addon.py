"""Keep a new, independent AndroidX runtime away from the host's R8-obfuscated ABI.
The original dex/native binaries are never changed by this module.
"""
from pathlib import Path
import subprocess
import zipfile

# Same-length names also allow relocation of the copied JNI binary's class names.
RELOCATIONS = (('androidx/', 'openport/'), ('androidx.', 'openport.'),
               ('android/support/', 'portapp/support/'), ('android.support.', 'portapp.support.'))


def rewrite(data, instrumentation=False):
    # Runner/registry live in the test APK; their references to app-provided
    # AndroidX dependencies must follow the app's relocated runtime.
    if instrumentation:
        data = data.replace('androidx/test/', '__runner__/test/').replace('androidx.test.', '__runner__.test.')
    for old, new in RELOCATIONS:
        assert len(old) == len(new)
        data = data.replace(old, new)
    if instrumentation:
        data = data.replace('__runner__/test/', 'androidx/test/').replace('__runner__.test.', 'androidx.test.')
    return data


def relocated_apk(apk, tool, folder, instrumentation=False):
    label = 'instrumentation' if instrumentation else 'addon'
    decoded = folder / f'{label}-decoded'
    subprocess.run(['java', '-Xmx2g', '-jar', str(tool), 'd', '-f', '-r', str(apk), '-o', str(decoded)], check=True)
    metadata = decoded / 'apktool.yml'
    metadata.write_text(metadata.read_text().replace('sdkInfo:\n', "sdkInfo:\n  minSdkVersion: '26'\n  targetSdkVersion: '35'\n"))
    count = 0
    for root in decoded.glob('smali*'):
        for path in root.rglob('*.smali'):
            source = path.read_text()
            changed = rewrite(source, instrumentation)
            if changed != source:
                path.write_text(changed)
                count += 1
    output = folder / f'{label}-relocated.apk'
    subprocess.run(['java', '-Xmx2g', '-jar', str(tool), 'b', str(decoded), '-o', str(output)], check=True)
    print(f'AndroidX isolation: {count} additive smali relocated; host untouched')
    return output
