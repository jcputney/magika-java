"""Append dependency and registry changes between two release tags."""
import subprocess
import sys
from xml.etree import ElementTree
from catalog import compare, registry, rows


def content(tag, path):
    return subprocess.check_output(["git", "show", f"{tag}:{path}"])


def versions(tag):
    pom = ElementTree.fromstring(content(tag, "pom.xml"))
    props = pom.find("{*}properties")
    return {p.tag.split("}")[-1].removeprefix("version."): p.text
            for p in props if p.tag.split("}")[-1].startswith("version.")}


if __name__ == "__main__":
    before, after = sys.argv[1:]
    previous, current = versions(before), versions(after)
    changed = [key for key in sorted(previous.keys() | current.keys())
               if previous.get(key) != current.get(key)]
    if changed:
        print("\n## Managed version changes\n")
        for key in changed:
            print(f"- {key} from {previous.get(key, 'absent')} to {current.get(key, 'absent')}")
    old = rows(content(before, registry))
    new = rows(content(after, registry))
    if old != new:
        print()
        compare(old, new)
