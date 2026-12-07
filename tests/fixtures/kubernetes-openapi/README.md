# Kubernetes OpenAPI schema fixture

`swagger-v1.33.3.json` is the upstream Kubernetes OpenAPI v2 schema used by the
Windows offline `kubectl apply --dry-run=client --validate=strict` gates.

- Source: `https://raw.githubusercontent.com/kubernetes/kubernetes/v1.33.3/api/openapi-spec/swagger.json`
- SHA-256: `2af5abf98554af1599e516f31f7f1698085e6faa12b816401f569c097b9f7ef6`

The CI workflow uses kubectl `v1.36.1` for its bundled Kustomize `v5.8.1`. The
offline server uses this Kubernetes `v1.33.3` fixture as the native schema and
adds structural schemas from pinned Gateway API, Envoy Gateway and cert-manager
CRDs before serving OpenAPI v2 protobuf to the client. Update the fixture and its
digest together when the native manifest contract needs a newer schema. When
changing the client or schemas, rerun the valid manifests and the strict
negative probes for native and extension resources.
