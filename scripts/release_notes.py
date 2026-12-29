#!/usr/bin/env python3
"""Publish ONLY changes since the previous signed Music release, in French.

Notes come from the files added or edited in nouveautes/ since that release, then
from CHANGEMENTS-VERSION.txt if it changed too. Commit subjects are a last resort
and only the French ones are used, so an English line never reaches the update popup.
"""
from __future__ import annotations
import argparse
import pathlib
import re
import subprocess

from french import is_french

NOTES_DIR = "nouveautes"
README = f"{NOTES_DIR}/LISEZ-MOI.txt"
DEFAULT = "- Améliorations de stabilité et de compatibilité."


def git(root: pathlib.Path, *args: str) -> str:
    return subprocess.check_output(
        ["git", "-c", "core.quotepath=off", *args], cwd=root, text=True, stderr=subprocess.DEVNULL
    ).strip()


def note_files(root: pathlib.Path, previous: str) -> list[str]:
    """Notes added or edited since previous, oldest name order."""
    names = git(root, "diff", "--name-only", "--diff-filter=AMR", previous, "HEAD", "--", NOTES_DIR).splitlines()
    return [name for name in names if name.endswith(".txt") and name != README]


def entries(text: str) -> list[str]:
    """One bullet per non-empty line; the app only displays lines that start with '- '."""
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    return [line if line.startswith("- ") else f"- {line.lstrip('*- ')}" for line in lines]


def commit_entries(root: pathlib.Path, previous: str) -> list[str]:
    selection = [f"{previous}..HEAD"] if previous else ["-12"]
    try:
        subjects = git(root, "log", "--no-merges", "--format=%s", *selection).splitlines()
    except subprocess.CalledProcessError:
        return []
    result = []
    for subject in subjects:
        if re.match(r"(refactor|docs|test|ci|chore|build|style)(\([^)]*\))?!?:|revert|merge |release ", subject, re.I):
            continue
        title = re.sub(r"^(fix|feat|perf)(\([^)]*\))?!?:\s*", "", subject, flags=re.I).strip()
        if title and is_french(title):
            result.append(f"- {title[0].upper()}{title[1:]}")
    return result


def notes(previous: str, root: pathlib.Path) -> str:
    found: list[str] = []
    if previous:
        try:
            for name in note_files(root, previous):
                found += entries((root / name).read_text(encoding="utf-8"))
        except subprocess.CalledProcessError:
            pass
    text = (root / "CHANGEMENTS-VERSION.txt").read_text(encoding="utf-8").strip()
    try:
        old = git(root, "show", f"{previous}:CHANGEMENTS-VERSION.txt") if previous else None
    except subprocess.CalledProcessError:
        old = None
    # If the file is unchanged, its content is historical and should NOT
    # reappear in the popup for a new version.
    if old != text:
        found += entries(text)
    if not found:
        found = commit_entries(root, previous)[:12]
    found = list(dict.fromkeys(found)) or [DEFAULT]
    return "## Modifications de cette version\n\n" + "\n".join(found) + "\n"


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("--previous", default="")
    cli.add_argument("--output", required=True)
    args = cli.parse_args()
    pathlib.Path(args.output).write_text(
        notes(args.previous, pathlib.Path(__file__).resolve().parents[1]),
        encoding="utf-8",
    )
