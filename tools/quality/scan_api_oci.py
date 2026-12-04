"""Scan both API runtime OCI platforms and preserve raw Grype and CycloneDX evidence."""

from argparse import ArgumentParser
from base64 import b64decode
from collections import Counter
from hashlib import file_digest
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile
from tempfile import TemporaryDirectory
from zipfile import ZipFile, BadZipFile

from verify_mysql_migrator_oci import GRYPE_VERSION, OCI_INDEX, SCOPES, archive_images, blocks_delivery, digest, require


def sha256(path):
    with path.open("rb") as stream:
        return file_digest(stream, "sha256").hexdigest()


def record_sha256(match):
    return digest(json.dumps(match, sort_keys=True, separators=(",", ":")).encode()).removeprefix("sha256:")


def write_release_receipt(path, summary_bytes, reviewed=None):
    summary = json.loads(summary_bytes)
    raw_count = sum(len(check["blocking"]) for check in summary["checks"])
    summary_hash = digest(summary_bytes).removeprefix("sha256:")
    if reviewed is None:
        require(raw_count == 0 and summary["rawBlockingPolicyPassed"] is True, "Raw approval requires zero blockers")
    else:
        require(raw_count > 0 and summary["rawBlockingPolicyPassed"] is False
                and reviewed["reviewedNotAffected"] == raw_count
                and reviewed["applicabilityGatePassed"] is True
                and reviewed["rawScanSummarySha256"] == summary_hash
                and reviewed["releaseIndexDigest"] == summary["releaseIndexDigest"]
                and "database" in summary,
                "Artifact review did not resolve every raw blocker")
    receipt = {
        "schema": "cryptoguard.api-oci-release.v1",
        "status": "passed",
        "mode": "artifact-review" if reviewed else "raw-clean",
        "releaseIndexDigest": summary["releaseIndexDigest"],
        "archiveSha256": summary["archiveSha256"],
        "sourceRevision": summary["sourceRevision"],
        "jarSha256": summary["jarSha256"],
        "rawScanSummarySha256": summary_hash,
        "rawBlockingMatches": raw_count,
    }
    if reviewed:
        receipt["reviewSha256"] = reviewed["reviewSha256"]
    with path.open("x", encoding="utf-8") as output:
        json.dump(receipt, output, indent=2)
        output.write("\n")


def release_index_digest(archive):
    with tarfile.open(archive, "r:") as tar:
        layout = tar.extractfile("index.json").read()
    descriptors = json.loads(layout)["manifests"]
    nested = [item for item in descriptors if item["mediaType"] == OCI_INDEX]
    if nested:
        require(len(descriptors) == len(nested) == 1, "Ambiguous OCI release index")
        return nested[0]["digest"]
    return digest(layout)


def verify_package_identity(archive, images, jar, revision):
    require(re.fullmatch(r"[a-f0-9]{40}", revision), "Expected the complete Git commit SHA")
    jar_hash = sha256(jar)
    with ZipFile(jar) as packaged:
        build_info = packaged.read("META-INF/build-info.properties").decode("utf-8")
    require([line for line in build_info.splitlines() if line.startswith("build.revision=")]
            == [f"build.revision={revision}"], "Packaged JAR revision differs")

    with tarfile.open(archive, "r:") as tar:
        for arch, image in images.items():
            config_path = "blobs/sha256/" + image["config"].removeprefix("sha256:")
            config = json.load(tar.extractfile(config_path))
            require(config["config"]["Labels"]["org.opencontainers.image.revision"] == revision,
                    f"OCI revision differs for {arch}")
            hashes = []
            for layer in image["layers"]:
                layer_path = "blobs/sha256/" + layer.removeprefix("sha256:")
                with tar.extractfile(layer_path) as stream, tarfile.open(fileobj=stream, mode="r|*") as files:
                    for item in files:
                        name = item.name.removeprefix("./").rstrip("/")
                        require(name not in {".wh.app", ".wh..wh..opq", "app/.wh.app.jar", "app/.wh..wh..opq"}
                                and (name != "app" or item.isdir()), f"Ambiguous API JAR path for {arch}")
                        if name == "app/app.jar":
                            require(item.isfile(), f"API JAR is not a regular file for {arch}")
                            with files.extractfile(item) as payload:
                                hashes.append(file_digest(payload, "sha256").hexdigest())
            require(hashes == [jar_hash], f"Expected exactly one copy of the packaged API JAR for {arch}")
    return jar_hash


def validate_scan(report, bom, arch, scope, image, database):
    source = report["source"]
    target = source["target"]
    manifest = b64decode(target["manifest"], validate=True)
    config = b64decode(target["config"], validate=True)
    require(
        source["type"] == "image" and target["os"] == "linux" and target["architecture"] == arch
        and target["manifestDigest"] == digest(manifest) == image["manifest"]
        and target["imageID"] == digest(config) == image["config"]
        and [layer["digest"] for layer in json.loads(manifest)["layers"]] == image["layers"]
        and [layer["digest"] for layer in target["layers"]] == json.loads(config)["rootfs"]["diff_ids"],
        f"Grype scanned a different OCI image for {arch}",
    )
    descriptor = report["descriptor"]
    require(descriptor["name"] == "grype" and descriptor["version"] == GRYPE_VERSION
            and descriptor["configuration"]["search"]["scope"] == scope,
            "Grype used a different version or layer scope")
    db = descriptor["db"]
    require(db["status"] == database and all(db["providers"].get(feed, {}).get("captured")
                                            for feed in ("ubuntu", "github", "nvd")),
            "Grype used a different database or lacks Ubuntu, GitHub, or NVD coverage")
    require(report["distro"]["name"].lower() == "ubuntu" and report["distro"]["version"]
            and not report.get("alertsByPackage") and not report.get("ignoredMatches"),
            "Grype could not verify complete Ubuntu advisory coverage")

    component = bom["metadata"]["component"]
    require(bom["bomFormat"] == "CycloneDX" and component["type"] == "container"
            and component["version"] == image["manifest"], "CycloneDX inventory is for a different image")
    purls = tuple(item.get("purl", "") for item in bom["components"])
    require(all(any(purl.startswith(prefix) for purl in purls) for prefix in (
        "pkg:deb/ubuntu/",
        "pkg:generic/oracle/openjdk@",
        "pkg:maven/com.crypto/crypto-api-service@",
        "pkg:maven/org.springframework.boot/spring-boot@",
        "pkg:maven/org.springframework/spring-webmvc@",
        "pkg:maven/org.mybatis/mybatis@",
    )), "Incomplete Ubuntu, JRE, or API Maven inventory")
    matches = report["matches"]
    require(isinstance(matches, list), "Invalid Grype match list")
    return matches


def audit(archive, evidence, grype, jar, revision, expected_release=None):
    archive_sha = sha256(archive)
    layout_id, images = archive_images(archive)
    release_id = release_index_digest(archive)
    require(expected_release is None or expected_release == release_id, "OCI release index digest differs")
    jar_sha = verify_package_identity(archive, images, jar, revision)
    scanner_sha = sha256(grype)
    policy = Path(__file__).with_name("verify_mysql_migrator_oci.py")
    policy_sha = sha256(policy)

    evidence.mkdir(parents=True, exist_ok=True)
    require(not any(evidence.iterdir()), f"Evidence directory must be empty: {evidence}")
    config = evidence / "grype-config.yaml"
    with config.open("x", encoding="utf-8") as stream:
        stream.write("{}\n")

    checks = []
    with TemporaryDirectory(prefix="grype-api-db-") as cache:
        allowed = ("PATH", "SYSTEMROOT", "WINDIR", "TMP", "TEMP", "SSL_CERT_FILE", "SSL_CERT_DIR")
        env = {key: os.environ[key] for key in allowed if key in os.environ}
        env.update(
            GRYPE_CHECK_FOR_APP_UPDATE="false",
            GRYPE_DB_CACHE_DIR=cache,
            GRYPE_DB_REQUIRE_UPDATE_CHECK="true",
            GRYPE_DB_VALIDATE_AGE="true",
            GRYPE_DB_VALIDATE_BY_HASH_ON_START="true",
            GRYPE_EXTERNAL_SOURCES_ENABLE="false",
        )

        def run(*args, timeout=600, stdout=None):
            subprocess.run([str(grype), "--config", str(config), *args], env=env,
                           timeout=timeout, check=True, stdout=stdout)

        version_path = evidence / "scanner-version.json"
        with version_path.open("wb") as output:
            run("version", "-o", "json", timeout=60, stdout=output)
        require(json.loads(version_path.read_bytes())["version"] == GRYPE_VERSION,
                f"Expected Grype {GRYPE_VERSION}")
        run("db", "update")
        status_path = evidence / "database.json"
        with status_path.open("wb") as output:
            run("db", "status", "-o", "json", timeout=60, stdout=output)
        database = json.loads(status_path.read_bytes())
        require(database["valid"] is True and database["built"] and database["from"].startswith("https://"),
                "Grype did not report a valid downloaded database")
        database_file = Path(database["path"]).resolve(strict=True)
        require(database_file.is_relative_to(Path(cache).resolve()), "Unexpected database location")
        database_sha = sha256(database_file)
        env["GRYPE_DB_AUTO_UPDATE"] = "false"

        for arch, image in sorted(images.items()):
            for scope in SCOPES:
                stem = f"{arch}-{scope}"
                report = evidence / f"{stem}.json"
                bom = evidence / f"{stem}.cdx.json"
                run(f"oci-archive:{archive}", "--platform", f"linux/{arch}", "--scope", scope,
                    "-o", f"json={report}", "-o", f"cyclonedx-json={bom}")
                matches = validate_scan(json.loads(report.read_bytes()), json.loads(bom.read_bytes()),
                                        arch, scope, image, database)
                blocking = [
                    {key: match["vulnerability"][key] for key in ("id", "severity", "fix")}
                    | {key: match["artifact"][key] for key in ("name", "version", "type")}
                    | {"recordSha256": record_sha256(match)}
                    for match in matches if blocks_delivery(match)
                ]
                checks.append({
                    "architecture": arch,
                    "scope": scope,
                    "manifest": image["manifest"],
                    "reportSha256": sha256(report),
                    "cycloneDxSha256": sha256(bom),
                    "matches": len(matches),
                    "blocking": blocking,
                    "severities": dict(Counter(match["vulnerability"]["severity"] for match in matches)),
                })
                print(f"{stem}: {len(matches)} matches, {len(blocking)} blocking", flush=True)

        require(sha256(database_file) == database_sha, "Vulnerability database changed during scanning")
    require(sha256(archive) == archive_sha and sha256(grype) == scanner_sha and sha256(policy) == policy_sha,
            "OCI archive, Grype, or blocking policy changed during scanning")

    passed = not any(check["blocking"] for check in checks)
    summary = {
        "archiveSha256": archive_sha,
        "layoutIndexDigest": layout_id,
        "releaseIndexDigest": release_id,
        "sourceRevision": revision,
        "jarSha256": jar_sha,
        "scannerSha256": scanner_sha,
        "database": database,
        "databaseSha256": database_sha,
        "policySha256": policy_sha,
        "checks": checks,
        "rawBlockingPolicyPassed": passed,
    }
    summary_bytes = (json.dumps(summary, indent=2) + "\n").encode()
    pending = evidence / "summary.tmp"
    pending.write_bytes(summary_bytes)
    summary_path = evidence / "summary.json"
    pending.rename(summary_path)
    if passed:
        write_release_receipt(evidence / "release-receipt.json", summary_bytes)
    return 0 if passed else 1


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("evidence", type=Path, help="empty directory for raw scans and summary.json")
    parser.add_argument("grype", type=Path, help=f"path to the Grype {GRYPE_VERSION} executable")
    parser.add_argument("--source-jar", required=True, type=Path)
    parser.add_argument("--source-revision", required=True)
    parser.add_argument("--release-index-digest", help="expected immutable OCI manifest-list digest")
    args = parser.parse_args()
    try:
        return audit(args.archive.resolve(strict=True), args.evidence.resolve(), args.grype.resolve(strict=True),
                     args.source_jar.resolve(strict=True), args.source_revision, args.release_index_digest)
    except (BadZipFile, KeyError, OSError, subprocess.SubprocessError, tarfile.TarError, TypeError, ValueError) as exc:
        parser.exit(2, f"API OCI audit failed: {exc}\n")


if __name__ == "__main__":
    raise SystemExit(main())
