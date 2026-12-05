#!/usr/bin/env python3
"""Release gate: the tag, the Android versionName and the iOS MARKETING_VERSION must agree, and the Android
versionCode must be higher than the previous release's (the in-app updater and Play both refuse anything else).

    check_versions.py --tag v0.5.6 --previous-tag v0.5.5

Reads the version fallbacks from android/app/build.gradle.kts and android/iosApp/project.yml, at HEAD and (via
`git show`) at the previous tag. Stdlib only; runs on Python 3.9.
"""
import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE = "android/app/build.gradle.kts"
PROJECT_YML = "android/iosApp/project.yml"

# The `?: 10` / `?: "0.5.5"` fallbacks after the -Ppostauto.version* property lookups.
_CODE = re.compile(r'versionCode\s*=.*?\?:\s*(\d+)')
_NAME = re.compile(r'versionName\s*=.*?\?:\s*"([^"]+)"')
_MARKETING = re.compile(r'^\s*MARKETING_VERSION:\s*"?([^"\s]+)"?\s*$', re.M)
_PROJECT = re.compile(r'^\s*CURRENT_PROJECT_VERSION:\s*"?(\d+)"?\s*$', re.M)


def parse(gradle_text, yml_text):
    """The four version values from the two files' text; raises ValueError naming what is missing."""
    found = {}
    for key, rx, text, cast in (
        ("versionCode", _CODE, gradle_text, int),
        ("versionName", _NAME, gradle_text, str),
        ("MARKETING_VERSION", _MARKETING, yml_text, str),
        ("CURRENT_PROJECT_VERSION", _PROJECT, yml_text, int),
    ):
        m = rx.search(text)
        if not m:
            raise ValueError("cannot find %s" % key)
        found[key] = cast(m.group(1))
    return found


def check(head, prev, tag):
    """The reasons this release must not go out (empty = fine)."""
    errors = []
    want = tag[1:] if tag.startswith("v") else tag
    if head["versionName"] != want:
        errors.append("tag %s != versionName %s" % (tag, head["versionName"]))
    # Compared with versionName, not the tag, so one wrong tag is one error; all three still end up equal.
    if head["MARKETING_VERSION"] != head["versionName"]:
        errors.append("MARKETING_VERSION %s != versionName %s" % (head["MARKETING_VERSION"], head["versionName"]))
    if head["versionCode"] <= prev["versionCode"]:
        errors.append("versionCode %d is not higher than the previous release's %d"
                      % (head["versionCode"], prev["versionCode"]))
    return errors


def _git_show(ref, path):
    return subprocess.run(["git", "show", "%s:%s" % (ref, path)], cwd=str(ROOT), check=True,
                          stdout=subprocess.PIPE, universal_newlines=True).stdout


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--tag", required=True)
    ap.add_argument("--previous-tag", required=True)
    args = ap.parse_args(argv)
    try:
        head = parse((ROOT / GRADLE).read_text(), (ROOT / PROJECT_YML).read_text())
        prev = parse(_git_show(args.previous_tag, GRADLE), _git_show(args.previous_tag, PROJECT_YML))
    except (ValueError, subprocess.CalledProcessError, OSError) as e:
        print("check_versions: %s" % e, file=sys.stderr)
        return 1
    errors = check(head, prev, args.tag)
    for e in errors:
        print("check_versions: %s" % e, file=sys.stderr)
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
