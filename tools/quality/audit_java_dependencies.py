"""审计 Maven Reactor 实际解析出的公共依赖坐标。"""
import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import quote
import xml.etree.ElementTree as ET


MAVEN = {"m": "http://maven.apache.org/POM/4.0.0"}
SCOPES = {"compile", "runtime", "provided", "test", "system", "import"}
COORDINATE = re.compile(r"[A-Za-z0-9_.+-]+")


def write_json(path, data):
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def read_reactor(root):
    pending = [root / "pom.xml"]
    reactor = {}
    while pending:
        pom = pending.pop()
        if not pom.is_relative_to(root) or pom in reactor:
            raise ValueError(f"Invalid or repeated reactor POM: {pom}")
        project = ET.parse(pom).getroot()
        group = project.findtext("m:groupId", namespaces=MAVEN) or project.findtext(
            "m:parent/m:groupId", namespaces=MAVEN
        )
        artifact = project.findtext("m:artifactId", namespaces=MAVEN)
        version = project.findtext("m:version", namespaces=MAVEN) or project.findtext(
            "m:parent/m:version", namespaces=MAVEN
        )
        packaging = project.findtext("m:packaging", "jar", MAVEN)
        if project.findall("m:profiles/m:profile/m:modules/m:module", MAVEN):
            raise ValueError(f"Reactor audit requires explicit coverage of profile-specific modules: {pom}")
        has_dependencies = bool(project.findall("m:dependencies/m:dependency", MAVEN))
        reactor[pom] = (group, artifact, version, packaging, has_dependencies)
        pending.extend(
            (pom.parent / module.text.strip() / "pom.xml").resolve()
            for module in project.findall("m:modules/m:module", MAVEN)
        )
    return reactor


def collect_dependencies(node, module, local_coordinates, ancestry, packages):
    group = node["groupId"]
    artifact = node["artifactId"]
    version = node["version"]
    if not all(COORDINATE.fullmatch(value) for value in (group, artifact, version)):
        raise ValueError(f"Non-exact Maven coordinate in {module}")
    if ancestry:
        scope = node["scope"]
        if scope not in SCOPES:
            raise ValueError(f"Unknown Maven scope {scope!r} in {module}")
        if (group, artifact, version) not in local_coordinates:
            packages[(f"{group}:{artifact}", version)].append({
                "module": module,
                "scope": scope,
                "type": node["type"],
                "classifier": node.get("classifier") or "",
                "path": [*ancestry, f"{group}:{artifact}:{version}"],
            })
    path = (*ancestry, f"{group}:{artifact}:{version}")
    children = node.get("children", [])
    if not isinstance(children, list):
        raise ValueError(f"Invalid dependency children in {module}")
    for child in children:
        collect_dependencies(child, module, local_coordinates, path, packages)


def prepare_input(root, output):
    packages = defaultdict(list)
    tree_reports = output / "maven-trees"
    sources = []
    reactor = read_reactor(root)
    local_coordinates = {value[:3] for value in reactor.values()}
    if len(local_coordinates) != len(reactor):
        raise ValueError("Repeated reactor GAV")
    for pom, (group, artifact, version, packaging, has_dependencies) in sorted(reactor.items()):
        module = pom.parent.relative_to(root)
        tree = pom.parent / "target" / "maven-audit-tree.json"
        raw_tree = tree.read_bytes()
        data = json.loads(raw_tree)
        tree_identity = (data["groupId"], data["artifactId"], data["version"], data["type"])
        if tree_identity != (group, artifact, version, packaging):
            raise ValueError(f"Maven dependency tree identity mismatch for {module}")
        if has_dependencies and not data.get("children"):
            raise ValueError(f"Missing dependency data for module {module}")
        collect_dependencies(data, module.as_posix(), local_coordinates, (), packages)
        archive = tree_reports / module / "tree.json"
        archive.parent.mkdir(parents=True, exist_ok=True)
        archive.write_bytes(raw_tree)
        sources.append({
            "module": module.as_posix(),
            "pom_sha256": hashlib.sha256(pom.read_bytes()).hexdigest(),
            "tree_sha256": hashlib.sha256(raw_tree).hexdigest(),
        })
    if not packages:
        raise ValueError("No public Maven dependencies found")
    write_json(output / "resolved-inventory.json", {
        "root_pom_sha256": hashlib.sha256((root / "pom.xml").read_bytes()).hexdigest(),
        "sources": sources,
        "packages": [
            {"name": name, "version": version, "occurrences": occurrences}
            for (name, version), occurrences in sorted(packages.items())
        ],
    })
    components = []
    for name, version in sorted(packages):
        group, artifact = name.split(":")
        purl = f"pkg:maven/{quote(group, safe='')}/{quote(artifact, safe='')}@{quote(version, safe='')}"
        components.append({
            "type": "library", "group": group, "name": artifact,
            "version": version, "purl": purl, "bom-ref": purl,
        })
    sbom = output / "java-tree.cdx.json"
    write_json(sbom, {"bomFormat": "CycloneDX", "specVersion": "1.5", "version": 1, "components": components})
    return sbom, set(packages)


def check_report(sbom, expected, report, scanner_status):
    if scanner_status not in {0, 1}:
        raise ValueError(f"OSV-Scanner exited with {scanner_status}")
    sources = json.loads(report.read_bytes())["results"]
    if len(sources) != 1:
        raise ValueError("Expected exactly one OSV-Scanner result source")
    source = sources[0]
    if source["source"]["type"] != "sbom" or Path(source["source"]["path"]).resolve() != sbom:
        raise ValueError("OSV-Scanner report source differs from the reactor SBOM")
    reported = set()
    findings = []
    for item in source["packages"]:
        package = item["package"]
        coordinate = (package["name"], package["version"])
        if package["ecosystem"] != "Maven" or coordinate in reported:
            raise ValueError(f"Unexpected or repeated scan coordinate: {coordinate}")
        reported.add(coordinate)
        vulnerabilities = item.get("vulnerabilities", [])
        if not isinstance(vulnerabilities, list):
            raise ValueError(f"Invalid advisory list for {coordinate}")
        for vulnerability in vulnerabilities:
            findings.append({"name": coordinate[0], "version": coordinate[1], "id": vulnerability["id"]})
    if reported != expected:
        raise ValueError(f"Scan coverage mismatch: {len(expected - reported)} missing, {len(reported - expected)} extra")
    if bool(findings) != (scanner_status == 1):
        raise ValueError("OSV-Scanner exit status does not match its findings")
    return findings


def audit(root, output, scanner):
    result = {}
    try:
        sbom, expected = prepare_input(root, output)
        config = output / "osv-clean.toml"
        config.write_text("# Unfiltered Maven dependency audit.\n", encoding="utf-8")
        report = output / "osv-report.json"
        with report.open("wb") as stdout, (output / "osv.stderr").open("wb") as stderr:
            run = subprocess.run(
                [str(scanner), "scan", "source", "-L", str(sbom), "--config", str(config),
                 "--no-resolve", "--all-packages", "--format=json"],
                stdin=subprocess.DEVNULL, stdout=stdout, stderr=stderr, timeout=120, check=False,
            )
        result["scanner_exit_code"] = run.returncode
        findings = check_report(sbom, expected, report, run.returncode)
        result.update(checked_coordinates=len(expected), findings=findings)
        for item in findings:
            print(f"{item['name']}:{item['version']} {item['id']}")
        print(f"Audited {len(expected)} Maven coordinates, {len(findings)} advisory matches.")
        return run.returncode
    except (OSError, ValueError, KeyError, TypeError, AttributeError, ET.ParseError, subprocess.TimeoutExpired) as error:
        result["error"] = str(error)
        print(f"Java dependency audit incomplete: {error}", file=sys.stderr)
        return 2
    finally:
        write_json(output / "audit-result.json", result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--scanner", type=Path, required=True)
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    return audit(Path.cwd(), output, args.scanner.resolve())


if __name__ == "__main__":
    raise SystemExit(main())
