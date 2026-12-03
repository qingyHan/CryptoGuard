"""核对 MySQL 迁移器 OCI 的镜像身份、清单覆盖和漏洞报告。"""

import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile
import tempfile


ARCHITECTURES = {"amd64", "arm64"}
OCI_INDEX = "application/vnd.oci.image.index.v1+json"
OCI_MANIFEST = "application/vnd.oci.image.manifest.v1+json"
SCOPES = ("squashed", "all-layers")
GRYPE_VERSION = "0.122.1"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(data):
    return "sha256:" + hashlib.sha256(data).hexdigest()


def archive_images(path):
    images = {}
    attestations = []
    with tarfile.open(path, "r:") as archive:
        members = {member.name: member for member in archive.getmembers()}
        require(len(members) == len(archive.getmembers()), "duplicate OCI archive paths")

        def read_blob(descriptor, *, metadata=False):
            expected = descriptor["digest"]
            require(re.fullmatch(r"sha256:[0-9a-f]{64}", expected), "invalid OCI digest")
            member = members["blobs/sha256/" + expected.removeprefix("sha256:")]
            require(member.isfile() and member.size == descriptor["size"], f"invalid blob {expected}")
            with archive.extractfile(member) as stream:
                if metadata:
                    data = stream.read()
                    actual = digest(data)
                else:
                    actual = "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest()
                    data = None
            require(actual == expected, f"blob checksum mismatch: {expected}")
            return data

        def read_index(raw):
            for descriptor in json.loads(raw)["manifests"]:
                kind = descriptor["mediaType"]
                manifest = read_blob(descriptor, metadata=True)
                if kind == OCI_INDEX:
                    read_index(manifest)
                    continue

                require(kind == OCI_MANIFEST, f"unexpected OCI descriptor: {kind}")
                platform = descriptor["platform"]
                artifact = descriptor.get("annotations", {})
                if (platform == {"os": "unknown", "architecture": "unknown"}
                        and artifact.get("vnd.docker.reference.type") == "attestation-manifest"):
                    attestation = json.loads(manifest)
                    config = attestation["config"]
                    reference = artifact["vnd.docker.reference.digest"]
                    data = json.loads(read_blob(config, metadata=True))
                    if config["mediaType"] == "application/vnd.oci.empty.v1+json":
                        require(data == {}, "attestation config must be empty")
                        require(
                            attestation["artifactType"] == "application/vnd.docker.attestation.manifest.v1+json"
                            and attestation["subject"]["digest"] == reference,
                            "attestation subject differs from descriptor reference",
                        )
                    else:
                        require(
                            config["mediaType"] == "application/vnd.oci.image.config.v1+json"
                            and data["os"] == "unknown" and data["architecture"] == "unknown",
                            "unexpected legacy attestation config",
                        )
                    require(bool(attestation["layers"]), "attestation has no statement layer")
                    for layer in attestation["layers"]:
                        require(layer["mediaType"] == "application/vnd.in-toto+json",
                                "unexpected attestation layer media type")
                        read_blob(layer)
                    attestations.append(reference)
                    continue
                arch = platform["architecture"]
                require(
                    platform["os"] == "linux" and arch in ARCHITECTURES and arch not in images,
                    f"unexpected or duplicate OCI platform: {platform}",
                )
                image = json.loads(manifest)
                config = json.loads(read_blob(image["config"], metadata=True))
                require(
                    config["os"] == "linux" and config["architecture"] == arch,
                    f"OCI config platform differs from descriptor: {platform}",
                )
                require(bool(image["layers"]), f"image for {arch} contains no layers")
                for layer in image["layers"]:
                    read_blob(layer)
                images[arch] = {
                    "manifest": descriptor["digest"],
                    "config": image["config"]["digest"],
                    "layers": [layer["digest"] for layer in image["layers"]],
                }

        root = archive.extractfile("index.json").read()
        read_index(root)
    require(images.keys() == ARCHITECTURES, f"missing OCI platform: {ARCHITECTURES - images.keys()}")
    require(set(attestations) <= {image["manifest"] for image in images.values()},
            "attestation references a manifest outside the validated images")
    return digest(root), images


def validate_scan(report, bom, arch, scope, image, database):
    source = report["source"]
    target = source["target"]
    require(
        source["type"] == "image"
        and target["os"] == "linux"
        and target["architecture"] == arch
        and target["manifestDigest"] == image["manifest"]
        and target["imageID"] == image["config"]
        and digest(base64.b64decode(target["manifest"], validate=True)) == image["manifest"],
        f"Grype scanned a different OCI image for {arch}",
    )
    descriptor = report["descriptor"]
    require(descriptor["name"] == "grype" and descriptor["version"] == GRYPE_VERSION, "unexpected scanner version")
    require(not report.get("ignoredMatches"), "scanner suppressed advisory matches")
    require(descriptor["configuration"]["search"]["scope"] == scope, "Grype used a different layer scope")
    db = descriptor["db"]
    require(db["status"] == database, "scan used a different vulnerability database")
    require(
        all(db["providers"].get(name, {}).get("captured") for name in ("alpine", "github", "nvd")),
        "vulnerability database is missing an Alpine, GitHub, or NVD feed",
    )
    require(report["distro"]["name"] == "alpine" and report["distro"]["version"], "Alpine release not detected")
    require(not report.get("alertsByPackage"), "Grype reported incomplete distro coverage")
    purls = [component.get("purl", "") for component in bom["components"]]
    require(
        bom["bomFormat"] == "CycloneDX"
        and any(purl.startswith("pkg:apk/") for purl in purls)
        and any(purl.startswith("pkg:maven/") and "/flyway-core@" in purl for purl in purls)
        and any(purl.startswith("pkg:maven/com.mysql/mysql-connector-j@") for purl in purls),
        "scan inventory is missing Alpine, Flyway or Connector/J packages",
    )
    matches = report["matches"]
    require(isinstance(matches, list), "invalid Grype match list")
    return len(matches)


def blocks_delivery(match):
    vulnerability = match["vulnerability"]
    severity = vulnerability["severity"]
    require(severity in {"Critical", "High", "Medium", "Low", "Negligible", "Unknown"},
            "unexpected advisory severity")
    if severity in {"Critical", "High", "Unknown"}:
        return True
    return vulnerability["fix"]["state"] == "fixed" and any(
        detail["type"] in {"exact-direct-match", "exact-indirect-match"}
        for detail in match["matchDetails"]
    )


def audit(path, evidence, grype):
    index, images = archive_images(path)
    with path.open("rb") as stream:
        archive_sha = hashlib.file_digest(stream, "sha256").hexdigest()
    (evidence / "oci-identity.json").write_text(
        json.dumps({"archiveSha256": archive_sha, "layoutIndexDigest": index, "images": images}, indent=2)
        + "\n",
        encoding="utf-8",
    )
    config = evidence / "grype-config.yaml"
    config.write_text("{}\n", encoding="utf-8")

    with tempfile.TemporaryDirectory(prefix="grype-db-") as cache:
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

        def run(*args):
            subprocess.run([grype, "--config", str(config), *args], env=env, timeout=600, check=True)

        run("db", "update")
        status_path = evidence / "database.json"
        with status_path.open("w", encoding="utf-8") as output:
            subprocess.run(
                [grype, "--config", str(config), "db", "status", "-o", "json"],
                env=env,
                timeout=60,
                check=True,
                stdout=output,
            )
        database = json.loads(status_path.read_text(encoding="utf-8"))
        require(
            database["valid"] is True and database["built"] and database["from"].startswith("https://"),
            "Grype did not report a valid downloaded database",
        )
        database_file = Path(database["path"]).resolve()
        require(database_file.is_relative_to(Path(cache).resolve()), "unexpected database location")
        with database_file.open("rb") as stream:
            database_sha = hashlib.file_digest(stream, "sha256").hexdigest()
        (evidence / "database-sha256.txt").write_text(database_sha + "\n", encoding="utf-8")
        # 四份扫描报告使用同一次成功刷新得到的数据库。
        env["GRYPE_DB_AUTO_UPDATE"] = "false"
        summaries = []
        for arch, image in sorted(images.items()):
            for scope in SCOPES:
                report = evidence / f"{arch}-{scope}.json"
                bom = evidence / f"{arch}-{scope}.cdx.json"
                run(
                    f"oci-archive:{path}", "--platform", f"linux/{arch}", "--scope", scope,
                    "-o", f"json={report}", "-o", f"cyclonedx-json={bom}",
                )
                data = json.loads(report.read_text(encoding="utf-8"))
                count = validate_scan(data, json.loads(bom.read_text(encoding="utf-8")),
                                      arch, scope, image, database)
                blocked = [item["vulnerability"]["id"] for item in data["matches"] if blocks_delivery(item)]
                summaries.append({"architecture": arch, "scope": scope,
                                  "matches": count, "blocking": blocked})
                print(f"linux/{arch} {scope} {image['manifest']}: {count} matches, {len(blocked)} blocking",
                      flush=True)
        with database_file.open("rb") as stream:
            require(hashlib.file_digest(stream, "sha256").hexdigest() == database_sha, "database changed during scan")
    with path.open("rb") as stream:
        require(hashlib.file_digest(stream, "sha256").hexdigest() == archive_sha, "OCI archive changed during scan")
    (evidence / "summary.json").write_text(json.dumps(summaries, indent=2) + "\n", encoding="utf-8")
    return sum(len(summary["blocking"]) for summary in summaries)


if __name__ == "__main__":
    archive, output_dir, scanner = sys.argv[1:]
    try:
        sys.exit(1 if audit(Path(archive), Path(output_dir), scanner) else 0)
    except (KeyError, OSError, subprocess.SubprocessError, tarfile.TarError, ValueError) as exc:
        sys.exit(f"MySQL migrator OCI audit failed: {exc}")
