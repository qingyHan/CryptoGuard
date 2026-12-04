"""Apply an explicit, artifact-bound applicability review to raw API OCI scan results."""

from argparse import ArgumentParser
from collections import Counter
import json
from pathlib import Path
import re

from scan_api_oci import record_sha256, release_index_digest, sha256, validate_scan, write_release_receipt
from verify_mysql_migrator_oci import SCOPES, archive_images, blocks_delivery, digest, require


def raw_blockers(images, scan_directory, summary):
    findings = set()
    seen = set()
    database = summary["database"] if "database" in summary else summary["manualImport"]
    require(database["valid"] is True, "The raw scan did not attest a valid vulnerability database")
    for check in summary["checks"]:
        arch, scope = check["architecture"], check["scope"]
        require(arch in images and scope in SCOPES and (arch, scope) not in seen,
                f"Unexpected or repeated scan scope: {arch} {scope}")
        seen.add((arch, scope))
        image = images[arch]
        stem = f"{arch}-{scope}"
        report_path = scan_directory / f"{stem}.json"
        bom_path = scan_directory / f"{stem}.cdx.json"
        report, bom = report_path.read_bytes(), bom_path.read_bytes()
        require(digest(report) == f"sha256:{check['reportSha256']}"
                and digest(bom) == f"sha256:{check['cycloneDxSha256']}",
                f"Raw scan or inventory changed: {stem}")
        require(image["manifest"] == check["manifest"], f"Summary platform manifest differs: {stem}")
        matches = validate_scan(json.loads(report), json.loads(bom), arch, scope, image, database)

        def key(match):
            artifact = match["artifact"]
            return match["vulnerability"]["id"], artifact["name"], artifact["version"], artifact["type"]

        blocking_matches = [match for match in matches if blocks_delivery(match)]
        blocked = Counter(key(match) for match in blocking_matches)
        reported = Counter((hit["id"], hit["name"], hit["version"], hit["type"]) for hit in check["blocking"])
        require(blocked == reported and len(matches) == check["matches"],
                f"Raw block count or components differ: {stem}")
        records = {(image["manifest"], scope, *key(match), record_sha256(match)) for match in blocking_matches}
        require(len(records) == len(blocking_matches), f"Indistinguishable duplicate blocking matches: {stem}")
        if "database" in summary:
            require(Counter(record[-1] for record in records) == Counter(hit["recordSha256"] for hit in check["blocking"]),
                    f"Summary raw blocking record digests differ: {stem}")
        findings.update(records)
    require(seen == {(arch, scope) for arch in images for scope in SCOPES}, "Incomplete API scan")
    return findings


def evaluate(archive, scan_summary, evidence_path, review_path, approved_review, expected_release, *,
             release_receipt=None):
    review_bytes = review_path.read_bytes()
    review_hash = digest(review_bytes).removeprefix("sha256:")
    require(re.fullmatch(r"[0-9a-f]{64}", approved_review) and review_hash == approved_review,
            "Review bytes differ from the independently approved SHA-256")
    archive_hash = sha256(archive)
    index, images = archive_images(archive)
    summary_bytes, evidence_bytes = scan_summary.read_bytes(), evidence_path.read_bytes()
    summary_hash = digest(summary_bytes).removeprefix("sha256:")
    summary, evidence, review = (json.loads(data) for data in (summary_bytes, evidence_bytes, review_bytes))
    require(summary["archiveSha256"] == evidence["archiveSha256"]
            == review["archiveSha256"] == archive_hash and review["indexDigest"] == index,
            "Applicability review does not cover this OCI archive")
    require(review["releaseIndexDigest"] == expected_release == release_index_digest(archive),
            "Applicability review does not cover the intended release index digest")
    require(summary.get("releaseIndexDigest", expected_release) == expected_release,
            "Raw scan summary has a different release index digest")
    require(review["rawScanSummarySha256"] == evidence["rawScanSummarySha256"] == summary_hash
            and digest(evidence_bytes) == f"sha256:{review['evidenceSha256']}"
            and review["jarSha256"] == evidence["jarSha256"] and evidence["rawScannerPolicyChanged"] is False,
            "Applicability review does not cover the supplied raw reports and byte proof")
    if "database" in summary:
        require(summary["jarSha256"] == review["jarSha256"], "Byte proof differs from the scanned API JAR")
    require(review["policySha256"] == summary["policySha256"] ==
            sha256(Path(__file__).with_name("verify_mysql_migrator_oci.py")),
            "The reviewed raw blocking policy has changed")
    require({arch: (row["manifest"], row["config"]) for arch, row in evidence["platforms"].items()} ==
            {arch: (row["manifest"], row["config"]) for arch, row in images.items()},
            "Byte proof does not cover both platform manifests and configs")

    findings = raw_blockers(images, scan_summary.parent, summary)
    reviewed = set()
    for decision in review["decisions"]:
        require(decision["status"] == "not_affected" and decision["reason"].strip() and decision["reference"],
                "Expected an explicit applicability disposition with evidence rationale")
        key = tuple(decision[name] for name in ("manifest", "scope", "id", "package", "version", "type", "recordSha256"))
        require(key not in reviewed and key in findings, "Disposition is repeated or outside the reviewed raw scan")
        reviewed.add(key)
    require(reviewed == findings, "The raw API scan contains blocking matches without an exact review")
    require(sha256(archive) == archive_hash, "OCI archive changed during applicability verification")
    result = {
        "archiveSha256": archive_hash, "indexDigest": index, "releaseIndexDigest": expected_release,
        "rawScanSummarySha256": summary_hash,
        "reviewSha256": review_hash, "rawBlockingMatches": len(findings),
        "reviewedNotAffected": len(reviewed), "applicabilityGatePassed": True,
    }
    if release_receipt:
        write_release_receipt(release_receipt, summary_bytes, result)
    return result


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("summary", type=Path)
    parser.add_argument("evidence", type=Path)
    parser.add_argument("review", type=Path)
    parser.add_argument("--approved-review-sha256", required=True)
    parser.add_argument("--release-index-digest", required=True)
    parser.add_argument("--release-receipt", type=Path)
    args = parser.parse_args()
    reviewed = evaluate(args.archive, args.summary, args.evidence, args.review,
                        args.approved_review_sha256, args.release_index_digest,
                        release_receipt=args.release_receipt)
    print(json.dumps(reviewed, indent=2))


if __name__ == "__main__":
    main()
