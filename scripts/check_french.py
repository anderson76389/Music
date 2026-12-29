#!/usr/bin/env python3
"""Check that what users read is in French: app texts and the notes of the next release.

Usage: check_french.py [--base COMMIT]. With --base, a change to the app since that
commit must also bring a French note in nouveautes/.
"""
from __future__ import annotations
import argparse
import pathlib
import re
import xml.etree.ElementTree as ET

from french import is_french
from release_notes import NOTES_DIR, README, entries, git, note_files

APP_SOURCES = ["app/src/main", "app/src/gms", "app/src/foss", "innertube/src/main"]
# Same word in both languages, or a name.
SAME_IN_FRENCH = {"YouTube Music"}
LITERAL = re.compile(r'(?:\bText\(\s*|\b(?:text|contentDescription)\s*=\s*)"([^"$\\]*[A-Za-z]{3}[^"$\\]*)"')


def strings(folder: pathlib.Path) -> dict[str, str]:
    found = {}
    for file in sorted(folder.glob("*.xml")):
        for node in ET.parse(file).getroot():
            if node.tag in ("string", "plurals", "string-array") and node.get("translatable") != "false":
                found[node.get("name")] = " ".join("".join(node.itertext()).split())
    return found


def untranslated_strings(root: pathlib.Path) -> list[str]:
    res = root / "app/src/main/res"
    french = strings(res / "values-fr")
    return [
        f"« {name} » ({text}) : ajoutez sa traduction dans app/src/main/res/values-fr/metrolist_strings.xml"
        for name, text in strings(res / "values").items()
        if name not in french and name != "app_name" and not text.startswith("@") and not is_french(text)
    ]


def literals(root: pathlib.Path) -> list[str]:
    problems = []
    source = root / "app/src/main/kotlin"
    for file in sorted(source.rglob("*.kt")):
        code = file.read_text(encoding="utf-8")
        for match in LITERAL.finditer(code):
            if match[1] not in SAME_IN_FRENCH and not is_french(match[1]):
                line = code.count("\n", 0, match.start()) + 1
                problems.append(f"{file.relative_to(root)}:{line} : « {match[1]} » est écrit en dur, utilisez une ressource traduite")
    return problems


def release_note(root: pathlib.Path, base: str) -> list[str]:
    problems = []
    files = note_files(root, base)
    for name in files:
        lines = entries((root / name).read_text(encoding="utf-8"))
        if not lines:
            problems.append(f"{name} est vide")
        problems += [f"{name} : « {line} » n’est pas en français" for line in lines if not is_french(line)]
    changed = git(root, "diff", "--name-only", base, "HEAD", "--", *APP_SOURCES)
    if changed and not files:
        problems.append(f"l’application change sans note de mise à jour : ajoutez un fichier dans {NOTES_DIR}/ (voir {README})")
    return problems


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("--base", default="")
    args = cli.parse_args()
    project = pathlib.Path(__file__).resolve().parents[1]
    found = untranslated_strings(project) + literals(project)
    if args.base:
        found += release_note(project, args.base)
    if found:
        raise SystemExit("Textes à mettre en français :\n- " + "\n- ".join(found))
    print("PASS: textes et notes de mise à jour en français")
