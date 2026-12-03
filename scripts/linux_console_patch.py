"""Pinned original-ABI hooks; no replacement screen or UI resource archive."""
from pathlib import Path
import shutil

ANCHOR = ('    invoke-static/range {v16 .. v28}, LD/Q1;->a(LS/p;LZ/M;JJFFLn/x;LO/a;LG/p;II)V\n\n'
          '    sget-object v3, LS/b;->n:LS/g;')
CALL = ('    invoke-static/range {p20 .. p20}, '
        'Ldev/openport/harness/console/ConsoleUi;->render(LG/p;)V')


def patch_linux(smali, replace_once):
    replace_once(smali / 'a/a.smali', ANCHOR,
                 ANCHOR.replace('\n\n    sget-object', '\n\n' + CALL + '\n\n    sget-object'))
    target = smali / 'dev/openport/harness/console'
    target.mkdir(parents=True, exist_ok=True)
    for name in ['ConsoleUi.smali', 'ConsoleLabel.smali']:
        shutil.copyfile(Path(__file__).parent / 'smali' / name, target / name)
