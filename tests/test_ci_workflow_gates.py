from pathlib import Path
import hashlib


ROOT = Path(__file__).resolve().parents[1]
PUBLIC_ENTRY_E2E_SPECS = {"public-entry-theme.spec.js"}
SPECIAL_RUNTIME_E2E_SPECS = {"local-demo-login.spec.js", "real-runtime-smoke.spec.js"}


def protected_e2e_specs():
    return [
        spec
        for spec in sorted((ROOT / "crypto-frontend" / "tests" / "e2e").glob("*.spec.js"))
        if spec.name not in PUBLIC_ENTRY_E2E_SPECS | SPECIAL_RUNTIME_E2E_SPECS
    ]


def test_frontend_ci_runs_core_playwright_e2e_gate():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
    package_json = (ROOT / "crypto-frontend" / "package.json").read_text(encoding="utf-8")

    assert '"test:e2e:core": "playwright test tests/e2e/dashboard.spec.js tests/e2e/market-kline.spec.js"' in package_json
    assert '"test:e2e:journeys": "playwright test tests/e2e/backtest-run.spec.js tests/e2e/alerts-copilot-theme.spec.js"' in package_json
    assert "name: Core Playwright e2e smoke" in workflow
    assert "run: npm run test:e2e:core" in workflow
    assert "name: Critical journey Playwright e2e" in workflow
    assert "run: npm run test:e2e:journeys" in workflow


def test_ci_runs_repository_governance_tests():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "name: Repository governance tests" in workflow
    assert "python -m pytest tests -q" in workflow
    assert "--ignore=tests/test_production_powershell_behavior.py" in workflow
    assert "--ignore=tests/test_production_readiness_powershell_behavior.py" in workflow
    assert "name: Production Secret materializer behavior" in workflow
    assert "python -m pytest tests/test_production_powershell_behavior.py -q" in workflow
    assert "name: Production release readiness behavior" in workflow
    assert "python -m pytest tests/test_production_readiness_powershell_behavior.py -q" in workflow


def test_ci_qualifies_mysql_migrations_with_dedicated_principal_and_multiarch_base():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
    migrator = (ROOT / "docker" / "mysql" / "Dockerfile.migrator").read_text(
        encoding="utf-8"
    )

    assert "CREATE USER 'migration_runner'@'%'" in workflow
    assert "GRANT ALL PRIVILEGES ON crypto_analysis.*" in workflow
    assert "-e FLYWAY_USER=migration_runner" in workflow
    assert "-e FLYWAY_USER=root" not in workflow
    assert "--platform linux/amd64,linux/arm64" in workflow
    assert (
        "flyway/flyway:13.2.0-alpine@"
        "sha256:f3b8f682e55a0cde89a13ad432e27f9df75902da50bc9a205344475756936ae0"
        in migrator
    )


def test_ci_provides_local_discovery_for_offline_kubectl_client_dry_runs():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
    discovery_server = ROOT / "tests" / "fake_kubernetes_discovery_server.py"

    readiness = (ROOT / "deploy" / "scripts" / "Test-K8sProductionReadiness.ps1").read_text(
        encoding="utf-8"
    )

    assert discovery_server.is_file()
    assert workflow.count("tests/fake_kubernetes_discovery_server.py") == 2
    assert workflow.count("$env:KUBECONFIG = $kubeconfig") == 2
    assert "kubectl apply --dry-run=client --validate=strict" in workflow
    assert "apply --dry-run=client --validate=strict" in readiness
    assert "--validate=false" not in workflow
    assert "--validate=false" not in readiness
    assert "offline Kubernetes discovery server did not become ready" in workflow


def test_offline_kubectl_validation_uses_pinned_openapi_and_negative_probe():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
    discovery = (ROOT / "tests" / "fake_kubernetes_discovery_server.py").read_text(
        encoding="utf-8"
    )
    schema = ROOT / "tests" / "fixtures" / "kubernetes-openapi" / "swagger-v1.33.3.json"

    assert schema.is_file()
    assert hashlib.sha256(schema.read_bytes()).hexdigest() == (
        "2af5abf98554af1599e516f31f7f1698085e6faa12b816401f569c097b9f7ef6"
    )
    assert 'path == "/openapi/v2"' in discovery
    assert "OPENAPI_SHA256" in discovery
    assert "unknownFieldMustBeRejected" in workflow
    assert workflow.count("strict validation accepted an unknown Kubernetes field") == 2


def test_windows_script_gate_pins_kubectl_and_forbids_powershell_skips():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "script-gates:" in workflow
    assert "runs-on: windows-latest" in workflow
    assert "Azure/setup-kubectl@c0c8b32d33a5244f1e5947304550403b63930415" in workflow
    assert "version: 'v1.33.3'" in workflow
    assert "unexpected kubectl version" in workflow
    assert workflow.count("CRYPTO_REQUIRE_PWSH: '1'") == 2
    assert "name: Pinned kubectl production overlay render" in workflow
    assert "name: Pinned kubectl stage overlay render" in workflow


def test_ci_syntax_checks_every_powershell_deployment_script():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert 'Get-ChildItem -LiteralPath "deploy/scripts" -Filter "*.ps1" -File' in workflow
    assert "[scriptblock]::Create" in workflow


    """根 pytest 不得收集拥有独立依赖环境的 Python 子项目。

    Sidecar 与 SDK 各自拥有依赖环境和 pytest 配置；若从仓库根自动发现它们，结果会取决于
    调用方 Python 版本和环境中的 LLM 设置，而不是包自身契约。
    """
    pytest_config = (ROOT / "pytest.ini").read_text(encoding="utf-8")

    assert "testpaths = tests" in pytest_config
    assert "python_files = test_*.py" in pytest_config


def test_surefire_preserves_jacoco_agent_instead_of_overwriting_argline():
    """Mockito/ByteBuddy agent 必须追加到 JaCoCo 生成的 argLine。"""
    root_pom = (ROOT / "pom.xml").read_text(encoding="utf-8")

    assert "<argLine>@{argLine} -javaagent:" in root_pom


def test_ci_runs_one_java_reactor_install_with_coverage_and_spotbugs_ratchets():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "run: mvn clean install" in workflow
    assert "mvn -pl crypto-api-service -am test" not in workflow
    assert "mvn -pl crypto-collector -am test" not in workflow
    assert "mvn -pl crypto-flink-jobs -am test" not in workflow
    assert "mvn -pl crypto-cognition -am test" not in workflow
    assert "tools/model/verify_signal_model.py" in workflow
    assert "mvn -q spotbugs:spotbugs" in workflow
    assert "tools/quality/spotbugs_baseline.py" in workflow


def test_ci_enforces_declared_frontend_and_python_static_quality_gates():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "npm run lint:check" in workflow
    assert "npm run format:check" in workflow
    assert "python -m pip install uv==0.12.3" in workflow
    assert "uv sync --frozen --extra dev" in workflow
    assert "crypto-cognition-py/pyproject.toml" in workflow
    assert "uv run --frozen --extra dev ruff check src tests promptfoo" in workflow
    assert "uv run --frozen --extra dev ruff format --check src tests promptfoo" in workflow
    assert "python -m ruff check src tests examples" in workflow
    assert "python -m ruff format --check src tests examples" in workflow
    assert "python tools/quality/source_conventions.py" in workflow


def test_jacoco_verify_phase_enforces_module_owned_line_and_branch_floors():
    root_pom = (ROOT / "pom.xml").read_text(encoding="utf-8")

    assert "<id>jacoco-check</id>" in root_pom
    assert "<haltOnFailure>true</haltOnFailure>" in root_pom
    assert "<haltOnFailure>false</haltOnFailure>" not in root_pom
    assert "<minimum>${jacoco.line.minimum}</minimum>" in root_pom
    assert "<minimum>${jacoco.branch.minimum}</minimum>" in root_pom
    for module in (
        "crypto-common",
        "crypto-collector",
        "crypto-flink-jobs",
        "crypto-cognition",
        "crypto-api-service",
    ):
        module_pom = (ROOT / module / "pom.xml").read_text(encoding="utf-8")
        assert "<jacoco.line.minimum>" in module_pom, module
        assert "<jacoco.branch.minimum>" in module_pom, module


def test_core_e2e_specs_mock_auth_refresh_without_backend():
    core_specs = [
        ROOT / "crypto-frontend" / "tests" / "e2e" / "dashboard.spec.js",
        ROOT / "crypto-frontend" / "tests" / "e2e" / "market-kline.spec.js",
    ]

    for spec in core_specs:
        content = spec.read_text(encoding="utf-8")
        assert "/api/auth/refresh" in content, f"{spec.name} must mock token refresh for CI e2e"


def test_protected_e2e_specs_mock_auth_refresh_without_backend():
    missing = []

    for spec in protected_e2e_specs():
        content = spec.read_text(encoding="utf-8")
        if "/api/auth/refresh" not in content:
            missing.append(spec.name)

    assert not missing, "E2E specs must mock token refresh for backend-free runs:\n" + "\n".join(missing)


def test_protected_e2e_specs_mock_current_user_without_backend():
    missing = []

    for spec in protected_e2e_specs():
        content = spec.read_text(encoding="utf-8")
        if "/api/auth/me" not in content:
            missing.append(spec.name)

    assert not missing, "E2E specs must mock current-user lookup for backend-free runs:\n" + "\n".join(missing)


def test_protected_e2e_specs_isolate_realtime_transport_without_backend():
    missing = []

    for spec in protected_e2e_specs():
        content = spec.read_text(encoding="utf-8")
        uses_shared_browser_mock = "installBackendFreeBrowserMocks" in content
        has_explicit_module_mocks = "sockjs-client" in content and "stompjs" in content
        if not uses_shared_browser_mock and not has_explicit_module_mocks:
            missing.append(spec.name)

    assert not missing, "Protected E2E specs must isolate realtime transport for backend-free runs:\n" + "\n".join(missing)


def test_public_entry_e2e_specs_do_not_fake_protected_session_dependencies():
    for spec_name in PUBLIC_ENTRY_E2E_SPECS:
        content = (ROOT / "crypto-frontend" / "tests" / "e2e" / spec_name).read_text(encoding="utf-8")
        assert "/api/auth/me" not in content
        assert "/api/auth/refresh" not in content
        assert "installBackendFreeBrowserMocks" not in content


def test_special_runtime_e2e_specs_keep_their_explicit_execution_boundaries():
    demo = (ROOT / "crypto-frontend/tests/e2e/local-demo-login.spec.js").read_text(
        encoding="utf-8"
    )
    real = (ROOT / "crypto-frontend/tests/e2e/real-runtime-smoke.spec.js").read_text(
        encoding="utf-8"
    )

    assert "进入本地演示" in demo
    assert "url.pathname.startsWith('/api/')" in demo
    assert "installBackendFreeBrowserMocks" in demo
    assert "REAL_RUNTIME_SMOKE !== 'true'" in real
    assert "REAL_RUNTIME_ADMIN_PASSWORD" in real
    assert "page.route" not in real


def test_core_e2e_specs_do_not_keep_versioned_api_alias_mocks():
    core_specs = [
        ROOT / "crypto-frontend" / "tests" / "e2e" / "dashboard.spec.js",
        ROOT / "crypto-frontend" / "tests" / "e2e" / "market-kline.spec.js",
    ]

    for spec in core_specs:
        content = spec.read_text(encoding="utf-8")
        assert "/api/v2/" not in content, f"{spec.name} must use unversioned API mocks"
