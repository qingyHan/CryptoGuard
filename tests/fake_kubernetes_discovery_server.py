#!/usr/bin/env python3
"""提供 kubectl 离线 client dry-run 所需的最小 Kubernetes discovery API。"""

from __future__ import annotations

import argparse
import hashlib
import json
import subprocess
import tempfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

import yaml

OPENAPI_SHA256 = "2af5abf98554af1599e516f31f7f1698085e6faa12b816401f569c097b9f7ef6"

CRD_SCHEMA_ASSETS = (
    (
        "gateway-api-v1.6.1.yaml",
        "24d931f22abd8e40c973264319ead7cfa09d0fb7716b7ab1ee2ff174cb063a73",
        "gateway.networking.k8s.io",
        "v1",
        {"GatewayClass", "Gateway", "HTTPRoute"},
    ),
    (
        "envoy-gateway-v1.10.0-crds.yaml",
        "c3cdee42c9224968d2d3174da16cdb3260711b15355be651fe7b25031e4006b5",
        "gateway.envoyproxy.io",
        "v1alpha1",
        {"BackendTrafficPolicy"},
    ),
    (
        "cert-manager-v1.21.2.yaml",
        "262fef78478492cd35b73a1b227106b7802f9c056361d1f561d04b32d751337f",
        "cert-manager.io",
        "v1",
        {"Certificate"},
    ),
)

GROUPS = {
    "apps/v1": [("deployments", "Deployment", True)],
    "autoscaling/v2": [("horizontalpodautoscalers", "HorizontalPodAutoscaler", True)],
    "batch/v1": [("jobs", "Job", True)],
    "networking.k8s.io/v1": [("networkpolicies", "NetworkPolicy", True)],
    "policy/v1": [("poddisruptionbudgets", "PodDisruptionBudget", True)],
    "v1": [
        ("configmaps", "ConfigMap", True),
        ("namespaces", "Namespace", False),
        ("persistentvolumeclaims", "PersistentVolumeClaim", True),
        ("secrets", "Secret", True),
        ("services", "Service", True),
    ],
}


def read_pinned_schema(path: Path, expected_digest: str) -> bytes:
    data = path.read_bytes()
    actual_digest = hashlib.sha256(data).hexdigest()
    if actual_digest != expected_digest:
        raise RuntimeError(
            f"{path.name} schema digest mismatch: "
            f"expected {expected_digest}, got {actual_digest}"
        )
    return data


def load_schemas(
    openapi_path: Path, crd_path: Path
) -> tuple[dict, dict[str, list[tuple[str, str, bool]]]]:
    openapi = json.loads(read_pinned_schema(openapi_path, OPENAPI_SHA256))
    # This discovery server never performs server-side validation.
    for path in openapi["paths"].values():
        if "patch" in path:
            path["patch"]["parameters"] = [
                parameter
                for parameter in path["patch"].get("parameters", [])
                if parameter.get("name") != "fieldValidation"
            ]
    groups = GROUPS.copy()
    for filename, digest, group, version, required_kinds in CRD_SCHEMA_ASSETS:
        resources = []
        asset = read_pinned_schema(crd_path / filename, digest)
        for crd in yaml.load_all(asset, Loader=yaml.CSafeLoader):
            if not crd or crd["kind"] != "CustomResourceDefinition":
                continue
            spec = crd["spec"]
            kind = spec["names"]["kind"]
            if spec["group"] != group or kind not in required_kinds:
                continue
            upstream_schema = next(
                entry["schema"]["openAPIV3Schema"]
                for entry in spec["versions"]
                if entry["name"] == version and entry["served"]
            )
            schema = project_v2_fields(upstream_schema)
            # CRDs declare a placeholder; the API server supplies ObjectMeta.
            schema["properties"]["metadata"] = {
                "$ref": "#/definitions/io.k8s.apimachinery.pkg.apis.meta.v1.ObjectMeta"
            }
            schema["x-kubernetes-group-version-kind"] = [
                {"group": group, "version": version, "kind": kind}
            ]
            openapi["definitions"][f"{group}.{version}.{kind}"] = schema
            resources.append(
                (spec["names"]["plural"], kind, spec["scope"] == "Namespaced")
            )
        if {kind for _, kind, _ in resources} != required_kinds:
            raise RuntimeError(f"{filename} is missing required resource schemas")
        groups[f"{group}/{version}"] = resources
    return openapi, groups


def project_v2_fields(schema: dict) -> dict:
    # Kubectl's OpenAPI v2 client uses structure and cannot evaluate CRD CEL.
    result = {
        key: schema[key]
        for key in ("type", "format", "required", "x-kubernetes-preserve-unknown-fields")
        if key in schema
    }
    if "properties" in schema:
        result["properties"] = {
            key: project_v2_fields(value) for key, value in schema["properties"].items()
        }
    if "items" in schema:
        result["items"] = project_v2_fields(schema["items"])
    if "additionalProperties" in schema:
        additional = schema["additionalProperties"]
        result["additionalProperties"] = (
            project_v2_fields(additional) if isinstance(additional, dict) else additional
        )
    return result


def openapi_protobuf(schema: dict) -> bytes:
    with tempfile.TemporaryDirectory(prefix="kube-discovery-") as directory:
        path = Path(directory) / "schema.json"
        output = path.with_suffix(".pb")
        path.write_text(json.dumps(schema, separators=(",", ":")), encoding="utf-8")
        # Gnostic interprets a Windows drive letter in the input path as a URL scheme.
        subprocess.run(
            ["gnostic", f"--pb-out={output.name}", path.name], cwd=directory, check=True
        )
        return output.read_bytes()


def api_group(name: str, version: str) -> dict[str, object]:
    group_version = f"{name}/{version}"
    return {
        "name": name,
        "versions": [{"groupVersion": group_version, "version": version}],
        "preferredVersion": {"groupVersion": group_version, "version": version},
    }


class DiscoveryHandler(BaseHTTPRequestHandler):
    openapi_schema: bytes
    groups: dict[str, list[tuple[str, str, bool]]]

    def do_GET(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
        path = urlsplit(self.path).path.rstrip("/") or "/"
        if path == "/openapi/v2":
            self._send_bytes(
                self.openapi_schema,
                content_type="application/octet-stream",
            )
            return
        if path == "/version":
            self._send(
                {
                    "major": "1",
                    "minor": "33",
                    "gitVersion": "v1.33.3-offline-discovery",
                }
            )
            return
        if path == "/api":
            self._send({"apiVersion": "v1", "kind": "APIVersions", "versions": ["v1"]})
            return
        if path == "/apis":
            groups = [
                api_group(*group_version.split("/", 1))
                for group_version in self.groups
                if group_version != "v1"
            ]
            self._send({"apiVersion": "v1", "kind": "APIGroupList", "groups": groups})
            return

        group_version = None
        if path == "/api/v1":
            group_version = "v1"
        elif path.startswith("/apis/"):
            candidate = path.removeprefix("/apis/")
            if candidate in self.groups:
                group_version = candidate
        if group_version is not None:
            resources = [
                {
                    "name": name,
                    "singularName": "",
                    "namespaced": namespaced,
                    "kind": kind,
                    "verbs": [
                        "create",
                        "delete",
                        "get",
                        "list",
                        "patch",
                        "update",
                        "watch",
                    ],
                }
                for name, kind, namespaced in self.groups[group_version]
            ]
            self._send(
                {
                    "apiVersion": "v1",
                    "kind": "APIResourceList",
                    "groupVersion": group_version,
                    "resources": resources,
                }
            )
            return

        self._send(
            {
                "apiVersion": "v1",
                "kind": "Status",
                "status": "Failure",
                "reason": "NotFound",
                "message": f"offline discovery has no object at {path}",
                "code": 404,
            },
            status=404,
        )

    def log_message(self, _format: str, *_args: object) -> None:
        return

    def _send(self, payload: dict[str, object], *, status: int = 200) -> None:
        body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self._send_bytes(body, content_type="application/json", status=status)

    def _send_bytes(
        self,
        body: bytes,
        *,
        content_type: str,
        status: int = 200,
    ) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--ready-file", type=Path, required=True)
    parser.add_argument(
        "--openapi-schema",
        type=Path,
        default=Path(__file__).parent
        / "fixtures"
        / "kubernetes-openapi"
        / "swagger-v1.33.3.json",
    )
    parser.add_argument("--crd-schema-dir", type=Path, required=True)
    args = parser.parse_args()

    schema, DiscoveryHandler.groups = load_schemas(args.openapi_schema, args.crd_schema_dir)
    DiscoveryHandler.openapi_schema = openapi_protobuf(schema)

    server = ThreadingHTTPServer(("127.0.0.1", args.port), DiscoveryHandler)
    args.ready_file.write_text(str(server.server_address[1]), encoding="utf-8")
    server.serve_forever()


if __name__ == "__main__":
    main()
