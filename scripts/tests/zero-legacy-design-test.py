"""CI-страж Дизайн-системы DSH 2.0: гарантирует 0% legacy 1.0 в продакшн-коде, ресурсах и активной документации."""

from __future__ import annotations

import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PROD_MODULES = ("app", "core", "feature", "plugin", "runtime")
UI_MODULES = ("app", "core", "feature", "plugin")

LEGACY_HEX_RE = re.compile(
    r"(?i)(?:0x(?:[0-9a-f]{2})?|#(?:[0-9a-f]{2})?)(5A4CF0|8B80FF|5B4FE8|FBFBFB|F5F5F8|0F1013|16171B|1C1A46|C2BBFF|"
    r"F6F4EF|ECE7DF|2F7DE1|1C1B18|111110|EAE5DC|1A1916|B05A1A|B4384C)(?![0-9a-f])"
)

LEGACY_SYMBOLS_RE = re.compile(
    r"\b(ic_dsh_fish_logo|DshPorcelain|DshGraphite|DshGroup|DshIconTile|DshTileColors|Si|SiTile)\b"
)

MATERIAL_ICONS_RE = re.compile(
    r"\bIcons\.(Rounded|Outlined|Filled|Default|AutoMirrored|Sharp|TwoTone)\b|androidx\.compose\.material\.icons\b"
)

LEGACY_FONTS_RE = re.compile(r"(?i)\b(Golos|Geologica|JetBrains\s*Mono)\b")

LEGACY_THEME_NAMES_RE = re.compile(r"(?i)(\bPorcelain\b|\bGraphite\b|Фарфор|Графит|\bAMOLED\b|\boled\b)")

ACTIVE_DOCS = (
    "CLAUDE.md",
    "README.md",
    "README.en.md",
    "docs/ARCHITECTURE.md",
    "docs/design/README.md",
    "docs/design/HANDOFF.md",
    "docs/design/tools/sweep.js",
)

ACTIVE_DOC_LEGACY_RE = re.compile(
    r"(?i)(dsh-prototype\.html|Фарфор|Графит|\bPorcelain\b|\bGraphite\b|\bGolos\b|\bGeologica\b|JetBrains\s*Mono)"
)

MAX_PROD_KT_LINES = 699


def iter_prod_files(modules: tuple[str, ...], suffixes: tuple[str, ...]) -> list[Path]:
    out: list[Path] = []
    for mod in modules:
        base = ROOT / mod
        if not base.exists():
            continue
        for path in sorted(base.rglob("*")):
            if not path.is_file() or path.suffix not in suffixes:
                continue
            posix = path.relative_to(ROOT).as_posix()
            if "/src/main/" in posix:
                out.append(path)
    return out


def find_regex_violations(paths: list[Path], pattern: re.Pattern[str]) -> list[str]:
    hits: list[str] = []
    for path in paths:
        rel = path.relative_to(ROOT).as_posix()
        text = path.read_text(encoding="utf-8", errors="ignore")
        for lineno, line in enumerate(text.splitlines(), 1):
            if pattern.search(line):
                hits.append(f"{rel}:{lineno}: {line.strip()[:140]}")
    return hits


class ZeroLegacyDesignTest(unittest.TestCase):
    def test_canonical_design2_artifacts_present_and_legacy_removed(self):
        design_dir = ROOT / "docs" / "design"
        self.assertFalse(
            (design_dir / "dsh-prototype.html").exists(),
            "Legacy docs/design/dsh-prototype.html must remain deleted",
        )
        for name in ("DSH2.html", "DSH2-System.html", "DSH2-Tokens.json", "DSH2-Map.csv"):
            self.assertTrue((design_dir / name).is_file(), f"Missing canonical DS 2.0 artifact: docs/design/{name}")

        lic_dir = ROOT / "core" / "designsystem" / "src" / "main" / "assets" / "licenses"
        for old_lic in ("OFL-geologica.txt", "OFL-golostext.txt", "OFL-jetbrainsmono.txt"):
            self.assertFalse((lic_dir / old_lic).exists(), f"Legacy font license must be removed: {old_lic}")
        for new_lic in ("OFL-noto-sans.txt", "OFL-liberation-serif.txt"):
            self.assertTrue((lic_dir / new_lic).is_file(), f"Missing DS 2.0 font license: {new_lic}")

        font_dir = ROOT / "core" / "designsystem" / "src" / "main" / "res" / "font"
        self.assertTrue(font_dir.is_dir(), "Missing core:designsystem font directory")
        expected_fonts = {
            "noto_sans_regular.ttf",
            "noto_sans_medium.ttf",
            "noto_sans_semibold.ttf",
            "noto_sans_mono_regular.ttf",
            "noto_sans_mono_medium.ttf",
            "liberation_serif_regular.ttf",
            "liberation_serif_italic.ttf",
        }
        present_fonts = {p.name for p in font_dir.glob("*") if p.is_file()}
        self.assertEqual(set(), expected_fonts - present_fonts, f"Missing DS 2.0 font files: {sorted(expected_fonts - present_fonts)}")
        for font_name in sorted(present_fonts):
            self.assertFalse(
                re.search(r"(?i)golos|geologica|jetbrains", font_name),
                f"Legacy font binary present: {font_name}",
            )

    def test_zero_legacy_hex_colors_in_production(self):
        files = iter_prod_files(PROD_MODULES, (".kt", ".xml"))
        hits = find_regex_violations(files, LEGACY_HEX_RE)
        self.assertEqual([], hits, "Legacy 1.0 hex colors found:\n" + "\n".join(hits))

    def test_zero_legacy_symbols_material_icons_and_fonts_in_production(self):
        kt_and_xml = iter_prod_files(PROD_MODULES, (".kt", ".xml"))
        kt_only = iter_prod_files(PROD_MODULES, (".kt",))
        sym_hits = find_regex_violations(kt_and_xml, LEGACY_SYMBOLS_RE)
        icon_hits = find_regex_violations(kt_only, MATERIAL_ICONS_RE)
        font_hits = find_regex_violations(kt_and_xml, LEGACY_FONTS_RE)
        self.assertEqual([], sym_hits, "Legacy design system symbols found:\n" + "\n".join(sym_hits))
        self.assertEqual([], icon_hits, "Material Icons.* found in production Kotlin:\n" + "\n".join(icon_hits))
        self.assertEqual([], font_hits, "Legacy font names found in production:\n" + "\n".join(font_hits))

    def test_zero_legacy_theme_names_and_amoled_in_ui_and_resources(self):
        ui_files = iter_prod_files(UI_MODULES, (".kt", ".xml"))
        hits = find_regex_violations(ui_files, LEGACY_THEME_NAMES_RE)
        self.assertEqual([], hits, "Legacy theme names or AMOLED references found:\n" + "\n".join(hits))

        host_theme = (ROOT / "feature/settings/src/main/kotlin/com/dsh/feature/settings/HostTheme.kt").read_text(
            encoding="utf-8"
        )
        m = re.search(r"VALUES\s*=\s*setOf\(([^)]+)\)", host_theme)
        self.assertIsNotNone(m, "HostTheme.VALUES definition not found")
        values = {s.strip().strip('"') for s in m.group(1).split(",") if s.strip()}
        self.assertEqual({"light", "dark", "system"}, values, f"HostTheme.VALUES must exclude AMOLED/oled: {values}")

    def test_zero_production_kotlin_files_at_or_above_700_lines(self):
        oversized: list[str] = []
        for path in iter_prod_files(PROD_MODULES, (".kt",)):
            lines = len(path.read_text(encoding="utf-8").splitlines())
            if lines > MAX_PROD_KT_LINES:
                oversized.append(f"{path.relative_to(ROOT).as_posix()}: {lines} lines (limit {MAX_PROD_KT_LINES})")
        self.assertEqual([], oversized, "Oversized production Kotlin files:\n" + "\n".join(oversized))

    def test_localization_parity_en_and_ru(self):
        issues: list[str] = []
        for res_dir in sorted(ROOT.rglob("src/main/res")):
            rel = res_dir.relative_to(ROOT).as_posix()
            if not any(rel.startswith(f"{m}/") for m in PROD_MODULES):
                continue
            val_en = res_dir / "values"
            val_ru = res_dir / "values-ru"
            if not val_en.is_dir():
                continue

            en_strings: set[str] = set()
            en_plurals: set[str] = set()
            ru_strings: set[str] = set()
            ru_plurals: set[str] = set()

            for xf in sorted(val_en.glob("*.xml")):
                root_el = ET.parse(xf).getroot()
                for el in root_el.findall("string"):
                    if el.attrib.get("translatable") == "false":
                        continue
                    en_strings.add(el.attrib["name"])
                for el in root_el.findall("plurals"):
                    en_plurals.add(el.attrib["name"])

            if val_ru.is_dir():
                for xf in sorted(val_ru.glob("*.xml")):
                    root_el = ET.parse(xf).getroot()
                    for el in root_el.findall("string"):
                        ru_strings.add(el.attrib["name"])
                    for el in root_el.findall("plurals"):
                        ru_plurals.add(el.attrib["name"])

            if en_strings or ru_strings or en_plurals or ru_plurals:
                miss_ru_s = sorted(en_strings - ru_strings)
                miss_en_s = sorted(ru_strings - en_strings)
                miss_ru_p = sorted(en_plurals - ru_plurals)
                miss_en_p = sorted(ru_plurals - en_plurals)
                if miss_ru_s:
                    issues.append(f"{rel}: missing in values-ru strings ({len(miss_ru_s)}): {miss_ru_s[:10]}")
                if miss_en_s:
                    issues.append(f"{rel}: missing in values strings ({len(miss_en_s)}): {miss_en_s[:10]}")
                if miss_ru_p:
                    issues.append(f"{rel}: missing in values-ru plurals ({len(miss_ru_p)}): {miss_ru_p[:10]}")
                if miss_en_p:
                    issues.append(f"{rel}: missing in values plurals ({len(miss_en_p)}): {miss_en_p[:10]}")

        self.assertEqual([], issues, "Localization parity issues:\n" + "\n".join(issues))

    def test_active_docs_synced_to_design2(self):
        doc_paths = [ROOT / rel for rel in ACTIVE_DOCS if (ROOT / rel).is_file()]
        self.assertEqual(len(ACTIVE_DOCS), len(doc_paths), "Expected all active docs to exist")
        hits = find_regex_violations(doc_paths, ACTIVE_DOC_LEGACY_RE)
        self.assertEqual([], hits, "Legacy references remaining in active docs:\n" + "\n".join(hits))

    def test_guard_patterns_catch_synthetic_regressions(self):
        self.assertIsNotNone(LEGACY_HEX_RE.search("Color(0xFF5A4CF0)"))
        self.assertIsNotNone(LEGACY_HEX_RE.search("Color(0xFF5A4CF0L)"))
        self.assertIsNotNone(LEGACY_HEX_RE.search('"#F6F4EF"'))
        self.assertIsNotNone(LEGACY_HEX_RE.search('"#FF5A4CF0"'))
        self.assertIsNotNone(LEGACY_SYMBOLS_RE.search("val c = DshPorcelain"))
        self.assertIsNotNone(LEGACY_SYMBOLS_RE.search("SiTile(icon, Si.c1)"))
        self.assertIsNotNone(MATERIAL_ICONS_RE.search("Icons.Rounded.Settings"))
        self.assertIsNotNone(MATERIAL_ICONS_RE.search("Icons.Sharp.Settings"))
        self.assertIsNotNone(MATERIAL_ICONS_RE.search("import androidx.compose.material.icons.Icons"))
        self.assertIsNotNone(LEGACY_THEME_NAMES_RE.search("AMOLED"))
        self.assertIsNotNone(LEGACY_THEME_NAMES_RE.search("Фарфор"))
        self.assertIsNone(LEGACY_HEX_RE.search("Color(0xFF1D4BFA)"))
        self.assertIsNone(MATERIAL_ICONS_RE.search("DshGlyphs.Settings"))


if __name__ == "__main__":
    unittest.main()
