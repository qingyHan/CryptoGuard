#!/usr/bin/env python3
"""提供 kubectl 离线 client dry-run 所需的最小 Kubernetes discovery API。"""

from __future__ import annotations

import argparse
import hashlib
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

OPENAPI_SHA256 = "2af5abf98554af1599e516f31f7f1698085e6faa12b816401f569c097b9f7ef6"

GROUPS = {
    "apps/v1": [("deployments", "Deployment", True)],
    "autoscaling/v2": [("horizontalpodautoscalers", "HorizontalPodAutoscaler", True)],
    "batch/v1": [("jobs", "Job", True)],
    "networking.k8s.io/v1": [
        ("ingresses", "Ingress", True),
        ("networkpolicies", "NetworkPolicy", True),
    ],
    "policy/v1": [("poddisruptionbudgets", "PodDisruptionBudget", True)],
    "v1": [
        ("configmaps", "ConfigMap", True),
        ("namespaces", "Namespace", False),
        ("persistentvolumeclaims", "PersistentVolumeClaim", True),
        ("secrets", "Secret", True),
        ("services", "Service", True),
    ],
}


def api_group(name: str, version: str) -> dict[str, object]:
    group_version = f"{name}/{version}"
    return {
        "name": name,
        "versions": [{"groupVersion": group_version, "version": version}],
        "preferredVersion": {"groupVersion": group_version, "version": version},
    }


class DiscoveryHandler(BaseHTTPRequestHandler):
    openapi_schema: bytes

    def do_GET(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
        path = urlsplit(self.path).path.rstrip("/") or "/"
        if path == "/openapi/v2":
            self._send_bytes(
                self.openapi_schema,
                content_type="application/json",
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
                for group_version in GROUPS
                if group_version != "v1"
            ]
            self._send({"apiVersion": "v1", "kind": "APIGroupList", "groups": groups})
            return

        group_version = None
        if path == "/api/v1":
            group_version = "v1"
        elif path.startswith("/apis/"):
            candidate = path.removeprefix("/apis/")
            if candidate in GROUPS:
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
                for name, kind, namespaced in GROUPS[group_version]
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
    args = parser.parse_args()

    openapi_schema = args.openapi_schema.read_bytes()
    actual_digest = hashlib.sha256(openapi_schema).hexdigest()
    if actual_digest != OPENAPI_SHA256:
        raise RuntimeError(
            "Kubernetes OpenAPI schema digest mismatch: "
            f"expected {OPENAPI_SHA256}, got {actual_digest}"
        )
    DiscoveryHandler.openapi_schema = openapi_schema

    server = ThreadingHTTPServer(("127.0.0.1", args.port), DiscoveryHandler)
    args.ready_file.write_text(str(server.server_address[1]), encoding="utf-8")
    server.serve_forever()


if __name__ == "__main__":
    main()
