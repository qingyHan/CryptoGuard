from pathlib import Path
import hashlib
import json
import re


ROOT = Path(__file__).resolve().parents[1]
# C-15 / N-19：前端已由 Vue 重建为 React，e2e 规格改为 tests/e2e/*.spec.ts，统一从 ./fixtures 引入 test；
# 原先按 *.spec.js 收集的规格已删除（收集结果为空，相关检查形同虚设），下列检查改为断言重建后的结构。
E2E_DIR = ROOT / "crypto-frontend" / "tests" / "e2e"
# 不登录即可打开的页面：不伪造会话依赖。
PUBLIC_ENTRY_E2E_SPECS = {"not-found.spec.ts"}


def e2e_specs():
    specs = sorted(E2E_DIR.glob("*.spec.ts"))
    assert specs, "未找到 e2e 规格（tests/e2e/*.spec.ts）"
    return specs


def protected_e2e_specs():
    return [spec for spec in e2e_specs() if spec.name not in PUBLIC_ENTRY_E2E_SPECS]


def test_frontend_ci_runs_full_playwright_regression():
    """CI 的前端作业跑完整的 Playwright 回归，并且只调用 package.json 里存在的脚本。

    C-15 / N-19：重建后脚本改名（lint:check 已不存在），原断言 test:e2e 恰为 "playwright test" 也已过时
    （现为 playwright 加结果核对）；FRONTEND_RESPONSIVE_AUDIT 不再被任何配置读取。改为断言：前端作业调用的
    每个 npm 脚本都存在，含契约门禁与 e2e，e2e 脚本以 playwright test 开头。
    """
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
    package_json = json.loads(
        (ROOT / "crypto-frontend" / "package.json").read_text(encoding="utf-8")
    )
    frontend_job = workflow.split("\n  frontend:\n", 1)[1]
    frontend_job = re.split(r"\n  [a-z][a-z0-9_-]*:\n", frontend_job, maxsplit=1)[0]
    scripts = re.findall(r"run: npm run ([A-Za-z0-9:_-]+)", frontend_job)

    assert package_json["scripts"]["test:e2e"].startswith("playwright test")
    assert {
        "lint",
        "format:check",
        "typecheck",
        "test:unit",
        "build",
        "verify:contracts",
        "test:e2e",
    } <= set(scripts)
    missing = [script for script in scripts if script not in package_json["scripts"]]
    assert not missing, f"CI 调用了不存在的前端脚本：{missing}"


def test_ci_runs_repository_governance_tests():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "name: Repository governance tests" in workflow
    assert "python -m pytest tests -q" in workflow
    assert "--ignore=tests/test_production_powershell_behavior.py" in workflow
    assert "--ignore=tests/test_production_readiness_powershell_behavior.py" in workflow
    assert "name: Production Secret materializer behavior" in workflow
    assert (
        "python -m pytest tests/test_production_powershell_behavior.py -q" in workflow
    )
    assert "name: Production release readiness behavior" in workflow
    assert (
        "python -m pytest tests/test_production_readiness_powershell_behavior.py -q"
        in workflow
    )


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
    assert "python3 tools/quality/verify_mysql_migrator_oci.py" in workflow
    assert "path: ${{ runner.temp }}/mysql-migrator-audit" in workflow
    assert (
        "flyway/flyway:13.13.0-alpine@"
        "sha256:ebea270d71794bf0fd2bd4d0282dd12be324d0efc0a55a81c0f654180591c124"
        in migrator
    )


def test_ci_provides_local_discovery_for_offline_kubectl_client_dry_runs():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
    discovery_server = ROOT / "tests" / "fake_kubernetes_discovery_server.py"

    readiness = (
        ROOT / "deploy" / "scripts" / "Test-K8sProductionReadiness.ps1"
    ).read_text(encoding="utf-8")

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
    assert workflow.count('unknown field "unknownFieldMustBeRejected"') == 3
    assert workflow.count("strict validation did not reject the unknown Kubernetes field") == 2
    assert "strict validation did not reject the GatewayClass controllerName type" in workflow
    assert (
        "'GatewayClass', 'Gateway', 'HTTPRoute', 'BackendTrafficPolicy', 'Certificate'"
        in workflow
    )
    assert workflow.count("'--crd-schema-dir'") == 2


def test_windows_script_gate_pins_kubectl_and_forbids_powershell_skips():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert "script-gates:" in workflow
    assert "runs-on: windows-latest" in workflow
    assert "Azure/setup-kubectl@c0c8b32d33a5244f1e5947304550403b63930415" in workflow
    assert "version: 'v1.36.1'" in workflow
    assert "538f4229eee91a17b34724da7daade7687393d6988e33b723c6c306572c13900" in workflow
    assert "$version.kustomizeVersion -cne 'v5.8.1'" in workflow
    assert "unexpected kubectl version" in workflow
    assert workflow.count("CRYPTO_REQUIRE_PWSH: '1'") == 2
    assert "name: Pinned kubectl production overlay render" in workflow
    assert "name: Pinned kubectl stage overlay render" in workflow


def test_ci_syntax_checks_every_powershell_deployment_script():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    assert (
        'Get-ChildItem -LiteralPath "deploy/scripts" -Filter "*.ps1" -File' in workflow
    )
    assert "[scriptblock]::Create" in workflow


def test_root_pytest_keeps_independent_python_projects_out_of_collection():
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

    install = 'mvn clean install "-Dbuild.revision=$revision"'
    assert workflow.count(install) == 1
    assert workflow.index("python3 tools/quality/bootstrap_mybatis_backport.py") < workflow.index(install)
    assert "mvn -pl crypto-api-service -am test" not in workflow
    assert "mvn -pl crypto-collector -am test" not in workflow
    assert "mvn -pl crypto-flink-jobs -am test" not in workflow
    assert "mvn -pl crypto-cognition -am test" not in workflow
    assert "tools/model/verify_signal_model.py" in workflow
    assert "mvn -q spotbugs:spotbugs" in workflow
    assert "tools/quality/spotbugs_baseline.py" in workflow


def test_ci_enforces_declared_frontend_and_python_static_quality_gates():
    workflow = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")

    # C-15 / N-19：重建后的 lint 脚本名为 lint（lint:check 已不存在，CI 原先在这一步失败）
    assert "npm run lint\n" in workflow
    assert "npm run format:check" in workflow
    assert "python -m pip install uv==0.12.19" in workflow
    assert "uv sync --locked --extra dev" in workflow
    assert "crypto-cognition-py/pyproject.toml" in workflow
    assert "uv audit --project crypto-cognition-py --locked" in workflow
    assert "uv audit --project crypto-cognition-sdk --locked" in workflow
    assert "uv run --frozen --extra dev ruff check src tests promptfoo" in workflow
    assert (
        "uv run --frozen --extra dev ruff format --check src tests promptfoo"
        in workflow
    )
    assert "uv run --frozen --extra dev ruff check src tests examples" in workflow
    assert "uv run --frozen --extra dev ruff format --check src tests examples" in workflow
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
    core_specs = [E2E_DIR / "dashboard.spec.ts", E2E_DIR / "market.spec.ts"]

    for spec in core_specs:
        content = spec.read_text(encoding="utf-8")
        assert "/api/auth/refresh" in content, (
            f"{spec.name} must mock token refresh for CI e2e"
        )


def test_protected_e2e_specs_mock_auth_refresh_without_backend():
    missing = []

    for spec in protected_e2e_specs():
        content = spec.read_text(encoding="utf-8")
        if "/api/auth/refresh" not in content:
            missing.append(spec.name)

    assert not missing, (
        "E2E specs must mock token refresh for backend-free runs:\n"
        + "\n".join(missing)
    )


def test_every_e2e_spec_runs_behind_the_fixture_that_refuses_unanswered_api_calls():
    """重建后会话续期带回当前用户，工作区不再请求 /api/auth/me；「每个规格都伪造当前用户」改为更严格的约束：
    每个规格都从 ./fixtures 引入 test，其自动 fixture 让任何未被样本应答的 /api 请求判为失败（不依赖后端）。"""
    fixtures = (E2E_DIR / "fixtures.ts").read_text(encoding="utf-8")
    assert "API requests that no sample answered" in fixtures
    assert "{ auto: true }" in fixtures
    missing = [
        spec.name
        for spec in e2e_specs()
        if "from './fixtures'" not in spec.read_text(encoding="utf-8")
    ]
    assert not missing, "E2E specs must import test from ./fixtures:\n" + "\n".join(
        missing
    )


def test_protected_e2e_specs_isolate_realtime_transport_without_backend():
    missing = []

    for spec in protected_e2e_specs():
        content = spec.read_text(encoding="utf-8")
        # 共享的 serveWorkspaceShell 关闭实时连接；个别规格自行 routeWebSocket
        if "serveWorkspaceShell" not in content and "routeWebSocket" not in content:
            missing.append(spec.name)

    assert not missing, (
        "Protected E2E specs must isolate realtime transport for backend-free runs:\n"
        + "\n".join(missing)
    )


def test_public_entry_e2e_specs_do_not_fake_protected_session_dependencies():
    for spec_name in PUBLIC_ENTRY_E2E_SPECS:
        content = (E2E_DIR / spec_name).read_text(encoding="utf-8")
        assert "/api/auth/me" not in content
        assert "/api/auth/refresh" not in content
        assert "serveWorkspaceShell" not in content


def test_special_runtime_e2e_specs_keep_their_explicit_execution_boundaries():
    """C-15：重建后没有「本地演示登录」与「真实运行时冒烟」两类特殊规格（Vue 的 local-demo-login.spec.js、
    real-runtime-smoke.spec.js 已删除）；边界改为：e2e 目录里只有经共享 fixture 运行、不连真实后端的 .spec.ts，
    不再残留旧的 .spec.js，也没有规格读取真实运行时的凭据变量。"""
    assert not list(E2E_DIR.glob("*.spec.js")), "残留 Vue 时期的 e2e 规格"
    for spec in e2e_specs():
        content = spec.read_text(encoding="utf-8")
        assert "REAL_RUNTIME" not in content, spec.name


def test_core_e2e_specs_do_not_keep_versioned_api_alias_mocks():
    core_specs = [*e2e_specs(), E2E_DIR / "samples.ts"]

    for spec in core_specs:
        content = spec.read_text(encoding="utf-8")
        assert "/api/v2/" not in content, f"{spec.name} must use unversioned API mocks"
