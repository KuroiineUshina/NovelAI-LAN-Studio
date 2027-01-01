"""Convert the desktop project's bundled Korean web fonts for Android resource loading."""
from pathlib import Path
from shutil import copyfile
from fontTools.ttLib import TTFont

root = Path(__file__).resolve().parents[1]
source = root.parent / "assets/fonts"
dest = root / "app/src/main"
(dest / "res/font").mkdir(parents=True,exist_ok=True)
(dest / "assets/fontlicenses").mkdir(parents=True,exist_ok=True)
for path in sorted(source.glob("*.woff2")):
    with TTFont(path) as font:
        font.flavor = None
        target = dest / "res/font" / (path.stem.lower() + (".otf" if "CFF " in font else ".ttf"))
        font.save(target)
        with TTFont(target) as updated:
            assert 0xD55C in updated.getBestCmap()
        print(target.name, target.stat().st_size)
for path in (source / "licenses").glob("*.txt"):
    copyfile(path,dest / "assets/fontlicenses" / path.name)

