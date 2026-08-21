# Kubernetes OpenAPI schema fixture

`swagger-v1.33.3.json` is the upstream Kubernetes OpenAPI v2 schema used by the
Windows offline `kubectl apply --dry-run=client --validate=strict` gates.

- Source: `https://raw.githubusercontent.com/kubernetes/kubernetes/v1.33.3/api/openapi-spec/swagger.json`
- SHA-256: `2af5abf98554af1599e516f31f7f1698085e6faa12b816401f569c097b9f7ef6`

The CI workflow pins kubectl to `v1.33.3`; update the binary version, this
fixture, its digest contract, and the negative unknown-field probe together.
