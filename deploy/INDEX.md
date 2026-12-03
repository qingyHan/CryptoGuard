# 部署与演练资产索引

本文只说明仓库中真实存在的部署/演练入口。脚本产出的报告是一次运行证据，不代表当前环境长期健康；
涉及容器、真实数据或外部服务的脚本必须在明确的目标环境执行。

## 责任边界

- 根 `docker-compose.yml`：本地平台编排的唯一入口；各模块 `Dockerfile` 只负责构建自身镜像。
- `deploy/k8s/base`：Kubernetes 公共资源；`overlays/{dev,stage,prod}` 只覆盖环境差异。
- 根 `.env.example`：Compose 平台变量模板；Sidecar 自带 `.env.example` 仅服务脱离 Compose 的单进程启动。
- `deploy/reports`：演练输出目录，不是源码事实源；不得把旧报告当作当前健康状态。

## 演练脚本

| 脚本 | 实际职责 | 关键输入/边界 |
|---|---|---|
| `Run-LocalAcceptanceGate.ps1` | 编排离线模块门禁，可选调用运行门禁 | `Skip*` 控制范围；运行门禁默认不启用 |
| `Run-LocalRuntimeGate.ps1` | 读取已启动环境的监控/ReleaseGate 并输出报告 | 支持 token 或管理员登录；不负责完整冷启动 |
| `Run-FaultInjectionDrill.ps1` | 重启/暂停 Kafka、ClickHouse、Redis 后观察恢复 | `Scenarios`、`FaultDurationSec`；需要容器权限和认证 API |
| `Run-DqAutonomyDrill.ps1` | 下发 DQ 人工处置并观察 collector 合规与释放 | `Exchange`、`SuppressedSymbols`、认证信息 |
| `Run-KafkaStress.ps1` | Kafka producer 压测并采集受保护监控快照 | `Rates`、`DurationSec`、`AuthToken`；监控失败即停止 |
| `Run-ReplayIdempotenceDrill.ps1` | 在独立 ClickHouse probe 库验证重放幂等 | `ClickHouseUrl`、`DryRun`；默认清理 probe 库 |
| `Run-ModelTrainingPipeline.ps1` | 调用真实训练/显式 bootstrap、验证产物并写报告 | `Source`、`MinSamples`、`NoFallbackSynthetic`、`DryRun`；不自动晋升 |
| `Run-ModelRollbackDrill.ps1` | 通过公开模型注册表走审批、晋升和回滚状态机 | `AccessToken`、两版本及 artifact；`DryRun` 不写入 |
| `Test-K8sProductionReadiness.ps1` | 将 prod overlay 物化为无 Secret、镜像 digest 固定的发布 bundle，并校验已提交 bundle 与 Argo 源一致 | `-MaterializeOnly` 只生成 bundle；完整门禁要求 40 位 Git SHA 且执行 client dry-run |
| `Test-K8sStageReadiness.ps1` | 使用显式非敏感 stage 输入渲染全部 `${STAGE_*}` 占位并严格离线校验临时 manifest | 输出必须位于 `deploy/reports`；只生成供人工 review 的证据，不 apply、不代表 admission |
| `Set-K8sProductionSecrets.ps1` | 仅在内存中构造、校验所有权并协调生产 Secret | 默认只校验；`-Apply` 还要求集群 server/namespace UID 双重绑定和 `-RestartWorkloads`；显式 clear 仅退役已在 live ConfigMap 关闭的渠道 |
| `Collect-DockerDesktopWslUsage.ps1` | 采集 Docker Desktop WSL 磁盘快照 | 仅 Windows/WSL；结果是可选 storage override |
| `Compact-DockerDesktopWslVhd.ps1` | 收缩指定 WSL VHD | 有宿主机副作用，先确认路径与停机窗口 |
| `Run-DockerSafeCleanup.ps1` | 按显式开关清理容器/镜像/cache，volume 默认不删 | `ConfirmAll`、各 `Prune*` 开关 |
| `Refresh-CveSnapshot.sh` | 生成 Maven 依赖快照；可选 OWASP dependency-check | `RUN_OWASP_CHECK=1` 才执行在线漏洞检查 |

脚本参数以文件顶部 `param(...)` 或 `--help` 为准。PowerShell 运行演练脚本由 Windows CI 做语法解析；
真实容器/集群副作用不在普通 PR 门禁中自动执行。

## Stage 环境边界

`deploy/k8s/overlays/stage` 是生产相似性模板，不再继承 base 中的开发 Secret、`ENV=dev`、本地数据库、
`crypto.local` 或 mutable image tag。它固定启用生产 Spring profile、删除两个内置 Secret、要求独立
OCI digest、显式 stage MySQL JDBC/Flyway TLS endpoint、受限且 network-aligned 的 MySQL egress CIDR、真实 ingress host 和
RWX StorageClass。CI 使用固定版本 kubectl 对真实 stage overlay 执行 Kustomize render、替换无敏感占位
值，并通过仓库内最小本地 discovery API 执行 client dry-run；该 discovery stub 只为 kubectl 提供离线
GVK/REST mapping，不是 Kubernetes admission、RBAC 或目标集群证据。目标 stage 集群的真实 CIDR、DNS、
StorageClass、Secret controller、admission 和镜像拉取仍必须另行验证，CI 占位值不是 stage 已部署证据。
实际 stage 发布前必须以显式非敏感资源参数运行 `Test-K8sStageReadiness.ps1`，将结果写入
`deploy/reports` 供人工审阅；禁止直接 apply 带 `${STAGE_*}` 的 overlay。该输出不是 GitOps 发布源，
脚本的 strict client validation 也不代表目标集群 admission/RBAC 成功。

## 生产 GitOps 发布边界

API 的 Kafka 消费组和进程内 STOMP broker 按单实例运行。API Deployment 使用单副本和 `Recreate`，API HPA 的上下限均为 1。从滚动更新切换时，清单同时清除旧的 `spec.strategy.rollingUpdate`。发布模板更新时，Kubernetes 先终止旧版本 Pod，再创建新实例。客户端按既有策略重连，断开期间的实时帧可能遗漏。日常发布及计划重启应更新 Deployment 的 Pod 模板，Pod 手动删除走不同的替换流程。 [Kubernetes Deployment 更新策略](https://kubernetes.io/docs/concepts/workloads/controllers/deployment/#recreate-deployment)

API 发布镜像从干净的源码提交构建。仓库 CI 对 `api-runtime` 和 `model-training-runtime` 执行同一校验。
外部制品流水线应在登记 stage/prod API 镜像 digest 前，对每个要发布的镜像变体执行同一检查。例如在源码 checkout 根目录：

```bash
revision=$(git rev-parse --verify HEAD)
mvn clean package -pl crypto-api-service -am "-Dbuild.revision=$revision"
docker build --target api-runtime --build-arg "BUILD_REVISION=$revision" \
  -f crypto-api-service/Dockerfile -t "crypto-api:$revision" .
bash tools/quality/verify_api_image_revision.sh "$revision" "crypto-api:$revision"
```

校验读取镜像的 `org.opencontainers.image.revision` 和镜像内 JAR 的 `build.revision`，并要求两者与源码提交的完整 SHA 一致。
发布多架构镜像时逐一校验目标平台的镜像内容，记录 OCI digest 与源码 SHA 的对应关系。JAR 源码 SHA 与下述发布 bundle 的 Git tag 提交各自记录。
未指定修订号的本地构建保留 `unknown` 元数据占位和原发行版本显示，无法通过发布修订校验。

`deploy/k8s/overlays/prod` 是发布输入模板，不是 Argo CD 可以直接消费的部署源。生产镜像必须分别提供
`sha256:<64 hex>` digest；不得以共享 tag、`latest` 或短 Git revision 代替。发布过程固定为：

1. 在无集群写入的环境运行 `Test-K8sProductionReadiness.ps1 -MaterializeOnly`，生成
   `deploy/releases/prod/manifests.yaml`。脚本会替换全部非敏感环境值、拒绝未解析 token、拒绝任何
   `Secret` 资源、校验所有镜像与其目标 workload 的 digest 对应关系、校验 Deployment 副本位于完整
   HPA 集合的边界内，并强制执行 `kubectl apply --dry-run=client`。API 的 `MYSQL_JDBC_URL` 与迁移器的
   `FLYWAY_URL` 必须同时使用 `sslMode=VERIFY_IDENTITY` 且指向相同 host、port、database；外部 MySQL
   还必须提供非 `/0`、octet/prefix 合法且 host bits 为零的 network-aligned
   `MYSQL_EGRESS_CIDR`。`CRYPTO_INGRESS_HOST` 必须是非占位的生产 DNS
   主机名，`MODEL_ARTIFACTS_RWX_STORAGE_CLASS` 必须明确指向目标环境已批准的 RWX StorageClass。
   MaterializeOnly 会先重新读取并校验同目录临时文件，只有字节哈希和 client dry-run 都通过才原子替换
   bundle；写后再次核对字节哈希。
2. 审阅并提交该 bundle，在远端创建符合 `refs/tags/crypto-prod-v<semver>` 的专用生产发布 tag。
   获得该 tag 指向的完整 40 位提交 SHA 后，不带 `-MaterializeOnly` 重新运行，同时显式提供
   `CRYPTO_GIT_RELEASE_REF` 与 `CRYPTO_GIT_REVISION`。完整门禁会解析轻量或 annotated tag 的最终 commit，
   要求它与 SHA 完全一致，并用 `git show <sha>:deploy/releases/prod/manifests.yaml` 与刚验证的 render
   做逐字节语义比较，只有一致时才在 `deploy/reports` 产生可应用的 Argo `Application`；Argo 固定读取
   `deploy/releases/prod`，不会读取带 token 的 overlay。普通分支或任意远端 ref 不能授权生产发布。
3. `crypto-secrets` 与 `crypto-migration-secrets` 不进入 bundle。仓库内经过离线契约验证的生产 Secret
   协调入口只有 `Set-K8sProductionSecrets.ps1`。组织若改用 External Secrets/SOPS，必须由该单一控制器同时实现
   本节的逐键职责、三阶段 overlap、CAS/fencing、API/Sidecar awaited rollout 与退役窗口，并在目标集群另行提供
   等价运行证据；仓库不会把“控制器已写 Secret”误当作“Pod 已刷新”。未具备这套外部协调证据时，生产轮换仅支持
   仓库 fallback。兜底脚本会拒绝带 `ownerReferences` 或其他 manager 的 Secret，禁止两个 writer 竞争；它要求
   PowerShell 7.2+，全量协调只读取完整凭据，通知退役只读取通知凭据，token-only 阶段只读取六个方向令牌。读取后的值会在第一次 `kubectl` 前从子进程
   继承环境中移除，避免 kubeconfig exec credential plugin 继承应用凭据。执行 `-Apply -RestartWorkloads` 前必须通过授权的集群管理路径仅预创建
   `crypto` namespace，并同时提供 `CRYPTO_KUBE_CONTEXT`、实际 API server 的
   `CRYPTO_EXPECTED_CLUSTER_SERVER` 和该 namespace 的 `CRYPTO_EXPECTED_NAMESPACE_UID`；任一身份不符
   即失败。脚本不会申请 cluster-scoped namespace 权限，并会复核写入 key 的名称和值。已有 API、Sidecar、
   Collector 会逐个完成 rollout；全新集群尚无这些 Deployment 时安全跳过，随后由 GitOps 使用已验证 Secret
   创建工作负载。固定引导顺序是“预创建 namespace → 记录 server/UID → 写 Secret → 首次同步 Application”。
4. 从旧 Argo 管理的 Secret 首次切换时是独立的两阶段所有权交接：先移除 `crypto-prod` 的
   `spec.syncPolicy.automated` 或显式设其 `enabled=false`，再设置
   `CRYPTO_CONFIRM_SECRET_HANDOFF=I_HAVE_PAUSED_ARGO_SECRET_MANAGEMENT` 并执行
   `-TakeOverExistingSecrets -Apply -RestartWorkloads`。脚本要求该 Application 存在，在线确认暂停状态，并要求
   tracking identity 精确等于 `crypto-prod:/Secret:crypto/<secret-name>`；generic instance label、tracking prefix、
   controller ownerReference 或其他来源对象均不能授权接管。所有既有 active token 在交接时也必须与输入逐字节一致；
   ownership handoff 不能充当绕过 overlap 的令牌替换。脚本随后才移除 Argo
   tracking metadata，并写入 `Prune=false`/`IgnoreExtraneous`；成功后才能应用第 2 步生成的新 Application。
5. 全量协调时，三个 `ALERT_*_ENABLED` 都必须显式提供；live `crypto-config` 已存在时必须逐项一致，启用渠道
   必须同时提供完整凭据。脚本以 manifest key schema 为权威，保留未显式提供的六个可选告警凭据并清除其他
   旧 key。退役渠道则只修改相应 key：先发布并确认 live `crypto-config` 中对应 flag 为 `false`，再传对应
   `-Clear*Credentials`；本地也必须显式提供同一 false 标志。退役操作拒绝任何渠道的替换凭据，Secret 存在
   时重启并等待 API；Secret 已不存在时保持无写入、无重启。
6. JWT 与双向内部 token 禁止原地单阶段替换。固定协议为：旧 active + 新 `*_ROTATION` 执行
   `-PrepareTokenRotation`；全部 rollout 成功后交换 active/rotation 执行 `-ActivateTokenRotation`。activate 先以
   CAS 写入新 active/旧 overlap，再重启并等待 API 与 Sidecar；只有两者 rollout 全部完成后，脚本才通过
   Kubernetes API server-side dry-run 响应取得可信集群时间，并以第二次 CAS 写入 activation timestamp。因此
   rollout 失败不会提前开始旧 JWT 的七天退役窗口，同状态重试会重新完成 rollout 后再封存时间。生产
   `JWT_REFRESH_EXPIRATION` 与 materializer 退役窗口共同固定为 `604800000` ms（7 天）；finalize 还会读取
   live `crypto-config` 并要求该值精确一致。确认旧 token 流量耗尽后，设置
   `CRYPTO_CONFIRM_TOKEN_RETIREMENT=I_HAVE_WAITED_FOR_OLD_JWT_TOKENS_TO_EXPIRE`，再执行
   `-FinalizeTokenRotation` 删除 overlap key。每次更新使用读取快照的 `resourceVersion` 执行 compare-and-swap，
   冲突即失败且不静默重试。Java 与 Sidecar 验证各自入站 active 和 overlap，但只签发/发送出站 active；token-only
   阶段只重启 API 与 Sidecar，不向 Collector 暴露或刷新任何内部令牌。普通全量协调检测到未完成 overlap 会失败关闭。
   三个 Deployment 均只通过逐键 `secretKeyRef` 获取职责内凭据，禁止整包 Secret 注入。
7. 真实集群的 admission、RBAC、Secret controller/Argo 交接、镜像拉取、Migration Job 与 rollout 健康
   仍属于目标环境运行证据；不得由离线 bundle、源码契约或 client dry-run 外推为运行成功。

发布报告和临时 Argo Application 只能进入 `deploy/reports`，不得提交。若 bundle 与给定提交不一致，
必须重新生成、审阅、提交并使用新的完整 SHA；禁止强行跳过比较。

## 模型工具

| 工具 | 真实用途 | 关键参数 |
|---|---|---|
| `tools/model/train_signal_model.py` | 从 ClickHouse 训练，输出 JSON 线性模型、权重和 manifest；synthetic 仅用于不可晋升的开发验证 | `--source`、`--symbols`、`--lookback-days`、`--min-samples`、`--output-dir` |
| `tools/model/generate_signal_model.py` | 生成明确标记为 bootstrap/synthetic 的开发产物 | `--output-dir`、`--model-name`、`--model-version`、`--role` |
| `tools/model/verify_signal_model.py` | 校验 JSON 线性模型、权重和 manifest 的结构/哈希一致性 | `--models-dir`；生产门禁使用 `--strict` |

真实训练依赖安装：

```bash
python3.12 -m venv .venv-model
source .venv-model/bin/activate
pip install -r tools/model/requirements.txt
python tools/model/train_signal_model.py \
  --source clickhouse \
  --symbols BTC-USDT,ETH-USDT \
  --min-samples 1000 \
  --output-dir tools/model/output
python tools/model/verify_signal_model.py --models-dir tools/model/output --strict
```

训练成功只产生候选 artifact，不代表模型可上线。注册、人工审批、晋升与回滚由模型注册表状态机负责；
默认关闭的 ADMIN/OPS 受控训练与 read-only shadow 比较已经实现，shadow 只写不可变审计且不会变更注册表状态。
当前没有自动重训调度、自动审批或自动晋升；`APPROVED → ACTIVE` 必须由人工显式执行。

## Managed dependencies for stage and production

Stage/production bundles do not deploy stateful platform services. Their overlays require explicit managed
`CLICKHOUSE_HOST`, `REDIS_HOST`, `KAFKA_BOOTSTRAP_SERVERS`, `POSTGRES_HOST` plus network-aligned
`*_EGRESS_CIDR` values; readiness rejects inherited local service names and opens only the fixed service ports
(ClickHouse HTTPS 8443, Redis TLS 6380, Kafka TLS 9093, PostgreSQL TLS 5432). Credentials remain Secret-managed and are
never embedded in these endpoint values.

## 推荐验证顺序


```powershell
./deploy/scripts/Run-LocalAcceptanceGate.ps1
./deploy/scripts/Run-LocalRuntimeGate.ps1 -AuthToken $env:RUNTIME_GATE_AUTH_TOKEN
./deploy/scripts/Run-KafkaStress.ps1 -AuthToken $env:KAFKA_STRESS_AUTH_TOKEN
```

第二、三条依赖已启动的真实环境。任何报告都应记录代码版本、环境、时间窗、样本量和失败项；缺少这些字段的
历史报告只能作为线索，不能升级路线图成熟度。
