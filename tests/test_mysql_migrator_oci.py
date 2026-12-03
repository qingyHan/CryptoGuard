import base64
from copy import deepcopy
from io import BytesIO
import importlib.util
import json
from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[1] / "tools/quality/verify_mysql_migrator_oci.py"
SPEC = importlib.util.spec_from_file_location("verify_mysql_migrator_oci", SCRIPT)
gate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gate)


def fixture(path, archs=("amd64", "arm64"), wrong_config=False, corrupt_layer=False, attestation=None):
    manifests = {}
    with tarfile.open(path, "w") as archive:
        def add(name, data):
            member = tarfile.TarInfo(name)
            member.size = len(data)
            archive.addfile(member, BytesIO(data))

        def blob(data, kind, corrupt=False):
            sha = gate.digest(data)
            add("blobs/sha256/" + sha.split(":")[1], b"x" + data[1:] if corrupt else data)
            return {"mediaType": kind, "digest": sha, "size": len(data)}

        children = []
        for arch in sorted(set(archs)):
            config = {"architecture": "arm" if wrong_config and arch == "arm64" else arch, "os": "linux"}
            layer = blob(arch.encode(), "application/vnd.oci.image.layer.v1.tar", corrupt_layer)
            config_blob = blob(json.dumps(config).encode(), "application/vnd.oci.image.config.v1+json")
            raw = json.dumps({"config": config_blob, "layers": [layer]}).encode()
            image = blob(raw, gate.OCI_MANIFEST)
            image["platform"] = {"os": "linux", "architecture": arch}
            children.append(image)
            manifests[arch] = raw
        if len(archs) > len(children):
            children.append(children[0])
        if attestation:
            reference = children[0]["digest"]
            legacy = attestation == "legacy"
            config = {"os": "unknown", "architecture": "unknown"} if legacy else {}
            config_type = ("application/vnd.oci.image.config.v1+json" if legacy
                           else "application/vnd.oci.empty.v1+json")
            statement = blob(b'{"_type":"https://in-toto.io/Statement/v1"}', "application/vnd.in-toto+json")
            metadata = {"config": blob(json.dumps(config).encode(), config_type), "layers": [statement]}
            if not legacy:
                subject = children[1] if attestation == "wrong-subject" else children[0]
                metadata.update(artifactType="application/vnd.docker.attestation.manifest.v1+json", subject=subject.copy())
            if attestation == "outside-index":
                reference = "sha256:" + "0" * 64
                metadata["subject"]["digest"] = reference
            artifact = blob(json.dumps(metadata).encode(), gate.OCI_MANIFEST)
            artifact["platform"] = {"os": "unknown", "architecture": "unknown"}
            artifact["annotations"] = {"vnd.docker.reference.type": "attestation-manifest",
                                       "vnd.docker.reference.digest": reference}
            children.append(artifact)
        nested = blob(json.dumps({"manifests": children}).encode(), gate.OCI_INDEX)
        add("index.json", json.dumps({"manifests": [nested]}).encode())
    return manifests


class GateTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "dual.tar"
        self.outputs = Path(self.temp.name) / "evidence"
        self.outputs.mkdir()
        self.manifests = fixture(self.path)
        _, self.images = gate.archive_images(self.path)
        self.db = {
            "schemaVersion": "v6.1.3", "valid": True, "built": "2026-12-03T00:00:00Z",
            "from": "https://grype.anchore.io/reference-db", "path": "cache/vulnerability.db",
        }
        self.bom = {
            "bomFormat": "CycloneDX",
            "components": [
                {"purl": "pkg:apk/alpine/busybox@1.37.0"},
                {"purl": "pkg:maven/org.flywaydb/flyway-core@13.2.0"},
                {"purl": "pkg:maven/com.mysql/mysql-connector-j@8.4.0"},
            ],
        }

    def report(self, arch, scope="squashed"):
        return {
            "source": {
                "type": "image",
                "target": {
                    "os": "linux", "architecture": arch,
                    "manifestDigest": self.images[arch]["manifest"], "imageID": self.images[arch]["config"],
                    "manifest": base64.b64encode(self.manifests[arch]).decode(),
                },
            },
            "descriptor": {
                "name": "grype", "version": gate.GRYPE_VERSION,
                "configuration": {"search": {"scope": scope}},
                "db": {
                    "status": deepcopy(self.db),
                    "providers": {name: {"captured": self.db["built"]} for name in ("alpine", "github", "nvd")},
                },
            },
            "distro": {"name": "alpine", "version": "3.23"},
            "matches": [],
        }

    def test_rejects_missing_duplicate_mislabelled_and_corrupted(self):
        for kwargs, message in [
            ({"archs": ("amd64",)}, "missing OCI platform"),
            ({"archs": ("amd64", "arm64", "amd64")}, "duplicate OCI platform"),
            ({"wrong_config": True}, "OCI config platform differs"),
            ({"corrupt_layer": True}, "blob checksum mismatch"),
        ]:
            with self.subTest(kwargs=kwargs), self.assertRaisesRegex(ValueError, message):
                fixture(self.path, **kwargs)
                gate.archive_images(self.path)

    def test_build_attestations_are_bound_to_runtime_manifests(self):
        for kind in ("modern", "legacy"):
            with self.subTest(kind=kind):
                fixture(self.path, attestation=kind)
                self.assertEqual(gate.archive_images(self.path)[1], self.images)
        fixture(self.path, attestation="wrong-subject")
        with self.assertRaisesRegex(ValueError, "subject differs"):
            gate.archive_images(self.path)
        fixture(self.path, attestation="outside-index")
        with self.assertRaisesRegex(ValueError, "outside the validated images"):
            gate.archive_images(self.path)

    def test_rejects_wrong_bytes_platform_scope_database_coverage_inventory_and_result(self):
        for change, message in [
            (lambda r, b: r["source"]["target"].update(architecture="amd64"), "different OCI image"),
            (lambda r, b: r["source"]["target"].update(imageID=self.images["amd64"]["config"]), "different OCI image"),
            (lambda r, b: r["source"]["target"].update(manifest=base64.b64encode(b"wrong raw").decode()), "different OCI image"),
            (lambda r, b: r["descriptor"]["configuration"]["search"].update(scope="all-layers"), "different layer scope"),
            (lambda r, b: r["descriptor"]["db"]["status"].update(built="different"), "different vulnerability database"),
            (lambda r, b: r["descriptor"]["db"]["providers"].pop("alpine"), "missing an Alpine"),
            (lambda r, b: r.update(ignoredMatches=[{"id": "filtered"}]), "suppressed advisory"),
            (lambda r, b: r["descriptor"].update(version="other"), "unexpected scanner version"),
            (lambda r, b: r.update(alertsByPackage=[{"alert": "eol"}]), "incomplete distro coverage"),
            (lambda r, b: b.update(components=[]), "inventory is missing"),
            (lambda r, b: r.update(matches=None), "invalid Grype match list"),
        ]:
            bom = deepcopy(self.bom)
            report = self.report("arm64")
            change(report, bom)
            with self.subTest(message=message), self.assertRaisesRegex(ValueError, message):
                gate.validate_scan(report, bom, "arm64", "squashed", self.images["arm64"], self.db)

    def test_audit_runs_four_scans_and_preserves_findings(self):
        seen = []
        def fake_grype(command, *, env, timeout, check, stdout=None):
            args = command[3:]
            self.assertTrue(check)
            self.assertEqual(env["GRYPE_DB_REQUIRE_UPDATE_CHECK"], "true")
            self.assertEqual(env["GRYPE_DB_VALIDATE_BY_HASH_ON_START"], "true")
            if args == ["db", "update"]:
                seen.append("db-update")
                return
            if args == ["db", "status", "-o", "json"]:
                seen.append("db-status")
                database = Path(env["GRYPE_DB_CACHE_DIR"]) / "vulnerability.db"
                database.write_bytes(b"synthetic database fixture")
                self.db["path"] = str(database)
                json.dump(self.db, stdout)
                return
            self.assertEqual(env["GRYPE_DB_AUTO_UPDATE"], "false")
            self.assertEqual(args[0], f"oci-archive:{self.path}")
            arch = args[2].split("/")[1]
            scope = args[4]
            seen.append(f"{arch}-{scope}")
            report = self.report(arch, scope)
            if arch == "arm64" and scope == "all-layers":
                report["matches"] = [{"vulnerability": {"id": "fixture-advisory", "severity": "High"}}]
            for argument, data in [(args[6], report), (args[8], self.bom)]:
                Path(argument.split("=", 1)[1]).write_text(json.dumps(data), encoding="utf-8")

        with patch.object(gate.subprocess, "run", side_effect=fake_grype):
            self.assertEqual(gate.audit(self.path, self.outputs, "fake-grype"), 1)
        self.assertEqual(seen, [
            "db-update", "db-status", "amd64-squashed", "amd64-all-layers", "arm64-squashed", "arm64-all-layers",
        ])
        self.assertEqual(len(list(self.outputs.glob("*.cdx.json"))), 4)

    def test_advisory_policy_blocks_high_unknown_or_fixable_exact_matches(self):
        match = {"vulnerability": {"severity": "Medium", "fix": {"state": "fixed"}},
                 "matchDetails": [{"type": "exact-indirect-match"}]}
        self.assertTrue(gate.blocks_delivery(match))
        match["matchDetails"][0]["type"] = "cpe-match"
        self.assertFalse(gate.blocks_delivery(match))
        match["vulnerability"]["severity"] = "High"
        self.assertTrue(gate.blocks_delivery(match))
        match["vulnerability"]["severity"] = "Unknown"
        self.assertTrue(gate.blocks_delivery(match))

    def test_update_failure_stops_before_scanning(self):
        with patch.object(gate.subprocess, "run", side_effect=subprocess.CalledProcessError(1, "grype")) as run:
            with self.assertRaises(subprocess.CalledProcessError):
                gate.audit(self.path, self.outputs, "fake-grype")
        self.assertEqual(run.call_count, 1)
        self.assertTrue((self.outputs / "oci-identity.json").is_file())
