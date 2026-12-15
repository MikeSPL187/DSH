"""Regression guard: forbid local function references (`::localFun`) in `@Composable` files.

In Kotlin 2.1 + Compose Strong Skipping Mode, `::localFun` compiles to a
`FunctionReferenceImpl` whose `equals()` ignores captured local variables.
Compose's lambda memoization then treats `::localFun` from recomposition N as
equal to recomposition 1, silently retaining stale snapshots (e.g. only the
first typed character in ChatScreen's `send()`).
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE_ROOTS = ("app", "feature", "core", "runtime", "plugin")

LOCAL_FUN_RE = re.compile(
    r"^\s{4,}(?:suspend\s+)?fun\s+(?:<[^>]+>\s+)?(?:[a-zA-Z_][a-zA-Z0-9_?.<>]*\.)?([a-zA-Z_][a-zA-Z0-9_]*)\s*\("
)
UNBOUND_REF_RE = re.compile(r"(?<![a-zA-Z0-9_.):])::([a-zA-Z_][a-zA-Z0-9_]*)")


def strip_comments_and_strings(source: str) -> str:
    """Strip //, nested /* ... */, char literals, and string/raw-string literals, keeping newlines."""
    out: list[str] = []
    i = 0
    n = len(source)
    block_depth = 0
    in_line_comment = False
    in_str = False
    in_char = False
    in_triple_str = False
    escaped = False
    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""
        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
                out.append("\n")
            i += 1
            continue
        if block_depth > 0:
            if ch == "/" and nxt == "*":
                block_depth += 1
                i += 2
            elif ch == "*" and nxt == "/":
                block_depth -= 1
                i += 2
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue
        if in_triple_str:
            if source[i : i + 3] == '"""':
                # Consume any trailing quotes belonging to the raw string (e.g. """" ends with literal ").
                while i < n and source[i] == '"':
                    i += 1
                in_triple_str = False
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue
        if in_str:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_str = False
            elif ch == "\n":
                in_str = False
                out.append("\n")
            i += 1
            continue
        if in_char:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == "'":
                in_char = False
            elif ch == "\n":
                in_char = False
                out.append("\n")
            i += 1
            continue
        if ch == "/" and nxt == "/":
            in_line_comment = True
            i += 2
            continue
        if ch == "/" and nxt == "*":
            block_depth = 1
            i += 2
            continue
        if source[i : i + 3] == '"""':
            in_triple_str = True
            i += 3
            continue
        if ch == '"':
            in_str = True
            i += 1
            continue
        if ch == "'":
            in_char = True
            i += 1
            continue
        out.append(ch)
        i += 1
    return "".join(out)


def find_local_fun_refs(source: str) -> list[tuple[int, str]]:
    cleaned = strip_comments_and_strings(source)
    if "@Composable" not in cleaned:
        return []
    lines = cleaned.splitlines()
    local_funs: set[str] = set()
    for line in lines:
        m = LOCAL_FUN_RE.match(line)
        if m:
            local_funs.add(m.group(1))
    if not local_funs:
        return []
    violations: list[tuple[int, str]] = []
    for lineno, line in enumerate(lines, 1):
        for m in UNBOUND_REF_RE.finditer(line):
            name = m.group(1)
            if name in local_funs:
                violations.append((lineno, name))
    return violations


class NoComposableLocalFunRefTest(unittest.TestCase):
    def test_detector_catches_stale_local_fun_reference(self) -> None:
        sample = """
@Composable
fun Demo(text: String) {
    fun send() { println(text) }
    Button(onClick = ::send)
}
"""
        self.assertEqual([(5, "send")], find_local_fun_refs(sample))

    def test_detector_handles_char_literal_quote_and_four_quote_raw_string(self) -> None:
        sample = '''
@Composable
fun Demo(text: String) {
    fun send() { println(text) }
    val trimmed = text.trim('"'); Button(onClick = ::send)
    val raw = """hello """"; Button(onClick = ::send)
}
'''
        self.assertEqual([(5, "send"), (6, "send")], find_local_fun_refs(sample))

    def test_detector_allows_explicit_lambda_top_level_ref_and_kdoc_mention(self) -> None:
        sample = """
private fun helper(x: String) = x.trim()

/** Avoid `::send` in Compose. */
@Composable
fun Demo(text: String) {
    fun send() { println(text) }
    val normalized = text.let(::helper)
    Button(onClick = { send() })
}
"""
        self.assertEqual([], find_local_fun_refs(sample))

    def test_no_production_composable_passes_local_fun_reference(self) -> None:
        offenders: list[str] = []
        for group in SOURCE_ROOTS:
            base = ROOT / group
            if not base.is_dir():
                continue
            for path in sorted(base.rglob("*.kt")):
                rel = path.relative_to(ROOT).as_posix()
                if "/src/test/" in rel or "/src/androidTest/" in rel:
                    continue
                hits = find_local_fun_refs(path.read_text(encoding="utf-8"))
                for lineno, name in hits:
                    offenders.append(f"{rel}:{lineno} uses ::{name}")
        self.assertEqual(
            [],
            offenders,
            "Found local function reference(s) in @Composable files (use explicit lambdas + live state instead):\n"
            + "\n".join(offenders),
        )


if __name__ == "__main__":
    unittest.main()
