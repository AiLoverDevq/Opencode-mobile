#!/usr/bin/env python3
"""Rebuild the real 0.8.0 host with two smali calls and an isolated #2 extra dex.

No decoded third-party library source is committed. The SHA-pinned APK is the
source of truth for original code/resources, unpacked by apktool on every build.
"""
import hashlib
import io
import json
import os
from pathlib import Path
import struct
import subprocess
import urllib.request
import zipfile
from relocate_addon import relocated_apk

ROOT = Path(__file__).resolve().parents[1]
APK_HASH = 'b81d8f81ca3f51c11aed4920f70adee32c84900e660c28bc6113ca819e73e17f'
TOOL_HASH = '56d59c524fc764263ba8d345754d8daf55b1887818b15cd3b594f555d249e2db'
BUILD = ROOT / 'build/original-host'
OUTPUT = ROOT / 'build/outputs/apk/restore-look/opencode-original-harness-debug.apk'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def run(*args):
    subprocess.run([str(a) for a in args], check=True, cwd=ROOT)


def replace_once(path, old, new):
    text = path.read_text()
    if text.count(old) != 1:
        raise RuntimeError(f'Hook ABI changed in {path}: expected exactly one anchor')
    path.write_text(text.replace(old, new))


def dex_classes(data):
    if not data.startswith(b'dex\n'):
        raise ValueError('Not a dex file')
    strings = struct.unpack_from('<I', data, 60)[0]
    types = struct.unpack_from('<I', data, 68)[0]
    count, definitions = struct.unpack_from('<II', data, 96)
    result = set()
    for n in range(count):
        type_index = struct.unpack_from('<I', data, definitions + n * 32)[0]
        string_index = struct.unpack_from('<I', data, types + type_index * 4)[0]
        offset = struct.unpack_from('<I', data, strings + string_index * 4)[0]
        while data[offset] & 0x80:
            offset += 1
        offset += 1
        result.add(data[offset:data.index(b'\0', offset)].decode())
    return result


def resource_archive(apk):
    result = io.BytesIO()
    with zipfile.ZipFile(apk) as source, zipfile.ZipFile(result, 'w', zipfile.ZIP_STORED) as resources:
        for name in source.namelist():
            if name in ('resources.arsc', 'AndroidManifest.xml') or name.startswith('res/'):
                resources.writestr(name, source.read(name))
    return result.getvalue()


def main():
    original = ROOT / 'OpenCode-Mobile-0.8.0-release.apk'
    if digest(original.read_bytes()) != APK_HASH:
        raise RuntimeError('Original APK digest differs: refusing unknown hook targets')
    addon = ROOT / 'app/build/outputs/apk/debug/app-debug.apk'
    if not addon.is_file():
        raise RuntimeError('Run ./gradlew assembleDebug first (builds additive dex)')
    BUILD.mkdir(parents=True, exist_ok=True)
    tool = BUILD / 'apktool-2.11.1.jar'
    if not tool.exists():
        urllib.request.urlretrieve('https://github.com/iBotPeaches/Apktool/releases/download/v2.11.1/apktool_2.11.1.jar', tool)
    if digest(tool.read_bytes()) != TOOL_HASH:
        raise RuntimeError('apktool SHA256 differs')
    # Private resources for the additive Activity, never merged into the host
    # resource table (whose shrunk IDs differ from the new runtime's R fields).
    resource_bytes = resource_archive(addon)
    addon = relocated_apk(addon, tool, BUILD)
    decoded = BUILD / 'decoded'
    run('java', '-jar', tool, 'd', '-f', original, '-o', decoded)
    smali = decoded / 'smali'
    hashes = {str(p.relative_to(smali)): digest(p.read_bytes()) for p in smali.rglob('*.smali')}
    activity = smali / 'dev/openport/mobile/MainActivity.smali'
    anchor = '    invoke-super/range {p0 .. p1}, Lb/o;->onCreate(Landroid/os/Bundle;)V'
    replace_once(activity, anchor, anchor + '\n\n    invoke-static/range {p0 .. p0}, Ldev/openport/harness/OriginalBridge;->install(Landroid/app/Activity;)V')
    drawer = smali / 'm1/d1.smali'
    anchor = '    invoke-static/range {v2 .. v7}, Lm1/e1;->b(Ljava/lang/String;Lm1/E;ZLA1/a;LG/p;I)V\n\n    sget-wide v27, Lm1/e1;->f:J'
    replace_once(drawer, anchor, anchor.replace('\n\n    sget-wide', '\n\n    iget-boolean v2, v0, Lm1/d1;->j:Z\n\n    iget-object v3, v0, Lm1/d1;->d:LA1/a;\n\n    invoke-static {v13, v2, v3}, Ldev/openport/harness/OriginalBridge;->drawerEntry(LG/p;ZLA1/a;)V\n\n    sget-wide'))
    changed = sorted(name for name, sha in hashes.items() if digest((smali / name).read_bytes()) != sha)
    if changed != ['dev/openport/mobile/MainActivity.smali', 'm1/d1.smali']:
        raise RuntimeError(f'Unexpected original code changes: {changed}')
    manifest = decoded / 'AndroidManifest.xml'
    replace_once(manifest, '    </application>', '''        <activity android:name="dev.openport.harness.WorkbenchActivity" android:exported="false" android:configChanges="orientation|screenSize|keyboardHidden" android:windowSoftInputMode="adjustResize" />
        <receiver android:name="dev.openport.harness.AlpineCallback" android:exported="false" />
    </application>''')
    # The original receivers/launcher/permissions/backup policy remain untouched.
    unsigned = BUILD / 'host-reassembled.apk'
    run('java', '-jar', tool, 'b', decoded, '-o', unsigned)
    combined = BUILD / 'combined.apk'
    with zipfile.ZipFile(original) as source, zipfile.ZipFile(addon) as extra, zipfile.ZipFile(unsigned) as host, zipfile.ZipFile(combined, 'w') as out:
        original_types = dex_classes(source.read('classes.dex'))
        additive_types = set()
        dex_names = sorted(n for n in extra.namelist() if n.startswith('classes') and n.endswith('.dex'))
        for name in dex_names:
            data = extra.read(name)
            if data[4:7] < b'038':
                raise RuntimeError(f'Additive dex lost API26/DEX038 metadata: {name}')
            classes = dex_classes(data)
            if classes & (original_types | additive_types):
                raise RuntimeError(f'Duplicate dex classes: {classes & (original_types | additive_types)}')
            additive_types |= classes
        if any(n.startswith(('LA1/', 'LG/', 'Lm1/')) for n in additive_types):
            raise RuntimeError('Compile-only original API stubs leaked into extra dex')
        # Preserve the original resource table and every binary resource/asset/native library.
        # apktool public IDs keep the rebuilt manifest references compatible with this table.
        preserved = [n for n in source.namelist() if n == 'resources.arsc' or n.startswith(('res/', 'assets/', 'lib/'))]
        preserved_set = set(preserved)
        for info in host.infolist():
            name = info.filename
            if name not in preserved_set and not name.startswith(('res/', 'assets/', 'lib/', 'META-INF/')):
                out.writestr(info, host.read(name))
        for name in preserved:
            out.writestr(source.getinfo(name), source.read(name))
        # New Compose owns an isolated JNI copy; preserve original library verbatim.
        from relocate_addon import rewrite
        for name in extra.namelist():
            if name.startswith('lib/') and name.endswith('/libandroidx.graphics.path.so'):
                native = extra.read(name).replace(b'androidx', b'openport')
                out.writestr(name.replace('libandroidx.', 'libopenport.'), native)
        for index, name in enumerate(dex_names, 2):
            out.writestr(f'classes{index}.dex', extra.read(name), compress_type=zipfile.ZIP_DEFLATED)
        out.writestr('assets/harness-resources.apk', resource_bytes, compress_type=zipfile.ZIP_DEFLATED)
        for name in ['assets/prompts/harness.txt', 'assets/licenses/Apache-2.0.txt']:
            if name in preserved_set:
                if source.read(name) != extra.read(name):
                    raise RuntimeError(f'Would overwrite original asset: {name}')
            else:
                out.writestr(name, extra.read(name), compress_type=zipfile.ZIP_DEFLATED)
    sdk = Path(os.environ.get('ANDROID_HOME', '/opt/android'))
    tools = sdk / 'build-tools/35.0.0'
    aligned = BUILD / 'aligned.apk'
    run(tools / 'zipalign', '-f', '-p', '4', combined, aligned)
    key = Path.home() / '.android/debug.keystore'
    if not key.exists():
        key.parent.mkdir(parents=True, exist_ok=True)
        run('keytool', '-genkeypair', '-keystore', key, '-storepass', 'android', '-alias', 'androiddebugkey', '-keypass', 'android', '-dname', 'CN=Android Debug,O=Android,C=US', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000')
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    run(tools / 'apksigner', 'sign', '--ks', key, '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--out', OUTPUT, aligned)
    run(tools / 'apksigner', 'verify', '--verbose', OUTPUT)
    # AGP may choose an SDK-specific debug keystore on CI. The instrumentation
    # APK must use the host's exact signing key, independent of that environment.
    test_input = ROOT / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'
    test_output = OUTPUT.parent / 'harness-ui-test.apk'
    if test_input.is_file():
        relocated_test = relocated_apk(test_input, tool, BUILD, instrumentation=True)
        run(tools / 'apksigner', 'sign', '--ks', key, '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--out', test_output, relocated_test)
        run(tools / 'apksigner', 'verify', '--verbose', test_output)
        certs = []
        for package in [OUTPUT, test_output]:
            report = subprocess.check_output([str(tools / 'apksigner'), 'verify', '--print-certs', str(package)], text=True)
            certs.append(next(line for line in report.splitlines() if 'certificate SHA-256 digest:' in line))
        if certs[0] != certs[1]:
            raise RuntimeError('Host and test signing certificates differ')

    with zipfile.ZipFile(original) as source, zipfile.ZipFile(OUTPUT) as final:
        for name in preserved:
            if source.read(name) != final.read(name):
                raise RuntimeError(f'Original binary resource changed: {name}')
        if not final.read('AndroidManifest.xml').startswith(b'\x03\x00\x08\x00'):
            raise RuntimeError('Manifest is not binary Android XML')
    proof = dict(original_sha256=APK_HASH, apktool_sha256=TOOL_HASH,
                 original_smali_files=len(hashes), changed_original_smali=changed,
                 preserved_binary_entries=len(preserved), extra_dex_classes=len(additive_types),
                 additive_resource_archive_sha256=digest(resource_bytes),
                 duplicate_dex_classes=0, test_apk_signed_with_host_key=test_input.is_file(), output_sha256=digest(OUTPUT.read_bytes()))
    (BUILD / 'provenance.json').write_text(json.dumps(proof, indent=2) + '\n')
    print(json.dumps(proof, indent=2))
    print(OUTPUT)


if __name__ == '__main__':
    main()
