"""Trims the Geist variable font to the weight range the interface uses.

The interface draws Geist at 400 (normal) to 700 (bold); the package ships the axis from 100 to 900,
so every face carries outlines it never shows. This keeps the axis between those weights, for each
Unicode subset the package splits it into, and writes the faces next to the stylesheet that declares
them (src/shared/styles/fonts/). Run it again after updating @fontsource-variable/geist or changing
the weights in use: `python scripts/fonts/trim-geist.py` (needs `pip install fonttools brotli`).
"""

from pathlib import Path

from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "node_modules" / "@fontsource-variable" / "geist" / "files"
TARGET = ROOT / "src" / "shared" / "styles" / "fonts"
SUBSETS = ["latin", "latin-ext", "cyrillic", "cyrillic-ext", "vietnamese"]
WEIGHTS = (400, 700)

TARGET.mkdir(parents=True, exist_ok=True)
for subset in SUBSETS:
    source = SOURCE / f"geist-{subset}-wght-normal.woff2"
    font = TTFont(source)
    trimmed = instantiateVariableFont(font, {"wght": WEIGHTS}, updateFontNames=False)
    trimmed.flavor = "woff2"
    target = TARGET / f"geist-{subset}-wght-{WEIGHTS[0]}-{WEIGHTS[1]}.woff2"
    trimmed.save(target)
    print(f"{subset}: {source.stat().st_size} -> {target.stat().st_size} bytes")
