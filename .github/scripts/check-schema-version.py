#!/usr/bin/env python3
"""Compares netlicensing-context.xsd and its version with the previous release tag.

The schema version is <package major>.<netlicensing-context.minor-version>. Fails when the schema
changed without a minor version bump, when the minor version changed without a schema change, or
when the bump is not the next minor version (the published versions must not have gaps). With a
new package major version the minor version must be 1.

Usage: check-schema-version.py [release-version]
Without a release version, the package version is the revision in pom.xml and the latest release
tag is the previous release.
"""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import NoReturn

SCHEMA_DIR = "NetLicensingClient/src/main/resources/schema"
SCHEMA = f"{SCHEMA_DIR}/netlicensing-context.xsd"
POM = "NetLicensingClient/pom.xml"
ROOT_POM = "pom.xml"
MINOR_PROPERTY = "netlicensing-context.minor-version"
POM_NS = {"m": "http://maven.apache.org/POM/4.0.0"}
RELEASE_TAG = re.compile(r"\d+\.\d+\.\d+")
LEGACY_SCHEMA = re.compile(r"netlicensing-context-(\d+\.\d+)\.xsd")


def fail(message: str) -> NoReturn:
    sys.exit(message)


def git(*args: str) -> bytes:
    return subprocess.run(["git", *args], check=True, capture_output=True).stdout


def git_lines(*args: str) -> list[str]:
    return git(*args).decode().split()


def parse_version(version: str) -> tuple[int, ...]:
    """"2.10.3" -> (2, 10, 3)"""
    return tuple(int(part) for part in version.split("."))


def pom_property(pom_xml: bytes, name: str) -> str | None:
    """Value of <properties><name> in a POM, or None."""
    element = ET.fromstring(pom_xml).find(f"m:properties/m:{name}", POM_NS)
    return element.text.strip() if element is not None and element.text else None


def previous_release(release: str | None) -> str:
    tags = [tag for tag in git_lines("tag", "--list") if RELEASE_TAG.fullmatch(tag)]
    if not tags:
        fail("No release tags found; fetch the full history with tags.")
    if release:
        tags = [tag for tag in tags if parse_version(tag) < parse_version(release)]
        if not tags:
            fail(f"No release before {release}.")
    return max(tags, key=parse_version)


def released_schema(tag: str) -> tuple[bytes, str]:
    """Schema content and version, e.g. "2.1", of a release."""
    files = git_lines("ls-tree", "--name-only", tag, f"{SCHEMA_DIR}/")
    if SCHEMA in files:
        minor = pom_property(git("show", f"{tag}:{POM}"), MINOR_PROPERTY)
        if minor is None:
            fail(f"No {MINOR_PROPERTY} in {POM} at {tag}.")
        version = f"{parse_version(tag)[0]}.{minor}"
        return git("show", f"{tag}:{SCHEMA}"), version
    # Releases up to 2.10.3 have no minor version property; the version is in the file name.
    for file in files:
        match = LEGACY_SCHEMA.fullmatch(Path(file).name)
        if match:
            return git("show", f"{tag}:{file}"), match.group(1)
    fail(f"No netlicensing-context schema in {tag}.")


def main() -> None:
    release = sys.argv[1] if len(sys.argv) > 1 else None
    package_version = release or pom_property(Path(ROOT_POM).read_bytes(), "revision")
    if package_version is None:
        fail(f"No revision in {ROOT_POM}.")
    prev_tag = previous_release(release)
    prev_schema, prev_version = released_schema(prev_tag)

    minor = pom_property(Path(POM).read_bytes(), MINOR_PROPERTY)
    if minor is None:
        fail(f"No {MINOR_PROPERTY} in {POM}.")
    major = parse_version(package_version)[0]
    version = f"{major}.{minor}"
    prev_major, prev_minor = parse_version(prev_version)

    if major != prev_major:
        if minor != "1":
            fail(f"New major version {major}; set {MINOR_PROPERTY} in {POM} to 1.")
        print(f"New major version; schema version {version} (previous release {prev_tag}: {prev_version}).")
        return

    if Path(SCHEMA).read_bytes() == prev_schema:
        if version != prev_version:
            fail(f"Schema version changed from {prev_version} ({prev_tag}) to {version}, but the schema did not.")
        print(f"Schema unchanged since {prev_tag}; version stays {version}.")
        return

    expected_minor = prev_minor + 1
    if version == prev_version:
        fail(f"Schema changed since {prev_tag}; set {MINOR_PROPERTY} in {POM} to {expected_minor}.")
    if int(minor) != expected_minor:
        fail(f"Schema version {version} does not follow {prev_version} ({prev_tag}); expected {major}.{expected_minor}.")
    print(f"Schema changed since {prev_tag}; version bumped from {prev_version} to {version}.")


if __name__ == "__main__":
    main()
