"""Palette audit for the CryptoGuard frontend design tokens.

Checks, for each theme in tokens.json:
  * WCAG 2.x contrast of text tokens, semantic foreground tokens and badges
    against the panel surface (ink1) and the raised surface (ink2);
  * WCAG 1.4.11 contrast of control borders;
  * colour separability of every pair inside each "separable set", under
    normal vision and simulated protanopia / deuteranopia / tritanopia
    (Machado, Oliveira & Fernandes 2009, severity 1.0), measured as
    Euclidean distance in OKLab x 100.

Exit code 1 when any rule fails, so the script can run as a CI gate.
Usage: python3 audit.py [tokens.json]
"""

from __future__ import annotations

import itertools
import json
import sys
from pathlib import Path

import numpy as np

CVD_MATRICES = {
    "protan": np.array([[0.152286, 1.052583, -0.204868], [0.114503, 0.786281, 0.099216], [-0.003882, -0.048116, 1.051998]]),
    "deutan": np.array([[0.367322, 0.860646, -0.227968], [0.280085, 0.672501, 0.047413], [-0.011820, 0.042940, 0.968881]]),
    "tritan": np.array([[1.255528, -0.076749, -0.178779], [-0.078411, 0.930809, 0.147602], [0.004733, 0.691367, 0.303900]]),
}
LMS_FROM_LINEAR = np.array([[0.4122214708, 0.5363325363, 0.0514459929], [0.2119034982, 0.6806995451, 0.1073969566], [0.0883024619, 0.2817188376, 0.6299787005]])
OKLAB_FROM_LMS = np.array([[0.2104542553, 0.7936177850, -0.0040720468], [1.9779984951, -2.4285922050, 0.4505937099], [0.0259040371, 0.7827717662, -0.8086757660]])


def to_rgb(hex_color: str) -> np.ndarray:
    value = hex_color.lstrip("#")
    return np.array([int(value[i : i + 2], 16) / 255 for i in (0, 2, 4)])


def to_linear(rgb: np.ndarray) -> np.ndarray:
    return np.where(rgb <= 0.04045, rgb / 12.92, ((rgb + 0.055) / 1.055) ** 2.4)


def luminance(hex_color: str) -> float:
    r, g, b = to_linear(to_rgb(hex_color))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast(a: str, b: str) -> float:
    high, low = sorted((luminance(a), luminance(b)), reverse=True)
    return (high + 0.05) / (low + 0.05)


def blend(fg: str, bg: str, alpha: float) -> str:
    mixed = to_rgb(fg) * alpha + to_rgb(bg) * (1 - alpha)
    return "#" + "".join(f"{round(v * 255):02x}" for v in mixed)


def oklab(linear_rgb: np.ndarray) -> np.ndarray:
    return OKLAB_FROM_LMS @ np.cbrt(LMS_FROM_LINEAR @ linear_rgb)


def delta(a: str, b: str, vision: str | None) -> float:
    la, lb = to_linear(to_rgb(a)), to_linear(to_rgb(b))
    if vision:
        la = np.clip(CVD_MATRICES[vision] @ la, 0, 1)
        lb = np.clip(CVD_MATRICES[vision] @ lb, 0, 1)
    return float(np.linalg.norm(oklab(la) - oklab(lb))) * 100


def audit(tokens: dict) -> list[str]:
    rules = tokens["rules"]
    failures: list[str] = []
    for theme in ("dark", "light"):
        t = tokens[theme]
        panel, raised = t["surface"]["ink1"], t["surface"]["ink2"]
        print(f"\n== {theme}")
        for name, value in {**t["text"], **{f"fg.{k}": v for k, v in t["fg"].items()}}.items():
            worst = min(contrast(value, panel), contrast(value, raised))
            ok = worst >= rules["minTextContrast"]
            print(f"  text  {name:16s} {value}  {worst:5.2f}  {'ok' if ok else 'FAIL'}")
            if not ok:
                failures.append(f"{theme}: {name} text contrast {worst:.2f}")
        for name, fg in t["fg"].items():
            badge_bg = blend(t["mark"][name], panel, t["badgeAlpha"])
            value = contrast(fg, badge_bg)
            ok = value >= rules["minTextContrast"]
            print(f"  badge {name:16s} {value:5.2f}  {'ok' if ok else 'FAIL'}")
            if not ok:
                failures.append(f"{theme}: badge {name} contrast {value:.2f}")
        border = contrast(t["control"]["ruleStrong"], panel)
        print(f"  control border            {border:5.2f}")
        if border < rules["minControlContrast"]:
            failures.append(f"{theme}: control border contrast {border:.2f}")
        for set_name, spec in rules["separableSets"].items():
            for a, b in itertools.combinations(spec["keys"], 2):
                if t["mark"][a] == t["mark"][b]:
                    continue
                scores = [delta(t["mark"][a], t["mark"][b], v) for v in (None, "protan", "deutan", "tritan")]
                ok = min(scores) >= spec["minDelta"]
                print(f"  ΔE {set_name:12s} {a}-{b}: " + " ".join(f"{s:5.1f}" for s in scores) + ("" if ok else "  FAIL"))
                if not ok:
                    failures.append(f"{theme}: {set_name} {a}-{b} min ΔE {min(scores):.1f}")
        for a, b, note in rules["acceptedWithRedundantEncoding"]:
            score = min(delta(t["mark"][a], t["mark"][b], v) for v in (None, "protan", "deutan", "tritan"))
            print(f"  accepted {a}-{b}: min ΔE {score:4.1f} — {note}")
    return failures


def main() -> int:
    path = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).with_name("tokens.json")
    failures = audit(json.loads(path.read_text(encoding="utf-8")))
    if failures:
        print("\nFAILED:\n  " + "\n  ".join(failures))
        return 1
    print("\nAll palette checks passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
