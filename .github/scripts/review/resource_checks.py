"""Android resource consistency checks.

Keeps the shipped locales in step with the English base and stops a
machine-translated locale from shadowing a hand-written one.
"""
import os
import re
import xml.etree.ElementTree as ElementTree
from pathlib import Path


def repository_root():
    """Walk up from this script to the repository root."""
    current = Path(__file__).resolve()
    for parent in current.parents:
        if (parent / "native" / "android" / "app" / "src" / "main" / "res").is_dir():
            return parent
    return current.parents[3]


RES = repository_root() / "native" / "android" / "app" / "src" / "main" / "res"

# The locales that actually ship: build.gradle.kts pins resourceConfigurations
# to these, and locales_config.xml offers them in the system picker.
SHIPPED = ("values", "values-zh")

# A locale directory that Android would match before the one we ship.
# "zh-rCN" is more specific than "zh", so a zh-CN device picks it up first
# and never sees values-zh.
FORBIDDEN_LOCALES = ("values-zh-rCN", "values-zh-rTW", "values-b+zh")

NAME = re.compile(r'<(?:string|plurals|string-array)\s[^>]*name="([^"]+)"')

# Only these carry text. Colours and styles are locale independent by design,
# so a locale directory is not expected to restate them.
TRANSLATABLE = ("string", "plurals", "string-array")


def locale_name(directory):
    """Return the BCP-47-ish qualifier of a res directory, "" for the base."""
    if directory == "values":
        return ""
    return directory[len("values-"):]


def resource_keys(directory):
    """Every translatable name= in one locale directory, across its files."""
    keys = set()
    for path in sorted(directory.glob("*.xml")):
        try:
            root = ElementTree.parse(path).getroot()
        except ElementTree.ParseError as error:
            raise ValueError(f"{path} is not valid XML: {error}") from None
        for element in root:
            if element.tag in TRANSLATABLE and element.attrib.get("name"):
                keys.add(element.attrib["name"])
    return keys


def duplicate_keys(directory):
    """Keys defined in more than one file of the same locale directory.

    Android merges the files and silently takes one of them, so a repeated
    name means one of the two is dead text nobody can see.
    """
    seen = {}
    duplicates = []
    for path in sorted(directory.glob("*.xml")):
        root = ElementTree.parse(path).getroot()
        for element in root:
            name = element.attrib.get("name")
            if not name or element.tag not in TRANSLATABLE:
                continue
            if name in seen:
                duplicates.append(f"{name} ({seen[name]} and {path.name})")
            else:
                seen[name] = path.name
    return duplicates


def check_resources(res=RES):
    """Return a list of problems; empty means the resources are consistent."""
    problems = []
    if not res.is_dir():
        return [f"Android resource directory is missing: {res}"]

    directories = sorted(path for path in res.iterdir()
                          if path.is_dir() and path.name.startswith("values"))
    for forbidden in FORBIDDEN_LOCALES:
        if (res / forbidden).is_dir():
            problems.append(
                f"{forbidden} shadows the shipped locale; remove it so devices "
                "fall back to values-zh")

    for directory in directories:
        duplicates = duplicate_keys(directory)
        for duplicate in duplicates:
            problems.append(f"{directory.name}: duplicate resource {duplicate}")

    base_keys = resource_keys(res / "values")
    for name in SHIPPED[1:]:
        directory = res / name
        if not directory.is_dir():
            problems.append(f"{name} is missing but {name} ships in the APK")
            continue
        locale_keys = resource_keys(directory)
        missing = sorted(base_keys - locale_keys)
        extra = sorted(locale_keys - base_keys)
        for key in missing:
            problems.append(f"{name}: missing {key}")
        for key in extra:
            problems.append(f"{name}: unknown {key}")
    return problems


def main(res=RES):
    problems = check_resources(res)
    if problems:
        print(f"Android resources have {len(problems)} problems:")
        for problem in problems:
            print(f"  {problem}")
        return 1
    print("Android resources match the English base and no locale shadows another")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
