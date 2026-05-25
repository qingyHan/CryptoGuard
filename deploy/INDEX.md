# 🛠️ Crypto 智能分析平台 v2 - 运维演练脚本与 Python 工具资产目录

本目录系统性整理了平台拥有的 **12 个 PowerShell 自动化与故障注入演练脚本** 以及 **3 个 Python 核心算法模型工具**，明确了每个脚本的职责、前置依赖、核心参数及生产执行命令，为平台自动化运维与灾备演练提供强力支撑。

---

## 1. PowerShell 自动化与演练脚本 (deploy/scripts/)

所有脚本均经过严格的高可用性校验，旨在实现平台一键构建、故障注入演练、Kafka 吞吐压测及多维度灾备自愈。

### 📋 脚本资产清单

| 脚本文件名 | 核心业务功能 | 前置依赖 | 核心参数及说明 |
| :--- | :--- | :--- | :--- |
| **`Run-LocalRuntimeGate.ps1`** | 本地全量一键编译与容器冷启动自愈门禁 | Docker / Podman, Maven, JDK 21 | 无需特殊参数。自动执行 maven 检查、编译打包、拉起容器及 Actuator 健康连通性测试。 |
| **`Run-LocalAcceptanceGate.ps1`** | 本地交付/验收准入校验，执行测试并输出覆盖率 | Maven, ClickHouse, Redis | 无需特殊参数。执行全量测试套件，验证 409 个测试通过，并拉起 JaCoCo 报告。 |
| **`Run-FaultInjectionDrill.ps1`** | 故障注入演练：模拟 Kafka 掉线、ClickHouse 故障与网络高延迟 | Podman / Docker | `-Target` (中间件名称), `-FailureDuration` (秒)。测试平台三层降级链及断流机制。 |
| **`Run-ReplayIdempotenceDrill.ps1`** | 历史成交重放与幂等性校验演练 | Kafka, Flink | `-Topic` (默认 `kline-events`), `-SampleCount` (默认 1000)。验证 `alertId` 幂等与去重报警。 |
| **`Run-DqAutonomyDrill.ps1`** | 数据质量（DQ）自愈与数据空洞自动填充演练 | ClickHouse, MySQL | `-RepairWindow` (默认 `30m`)。自动扫描并修复 Flink 迟到乱序数据。 |
| **`Run-KafkaStress.ps1`** | Kafka 高吞吐实时交易数据压力测试 | Kafka | `-Throughput` (条/秒), `-Duration` (秒)。测试 Collector 与 Flink 吞吐极限。 |
| **`Run-ModelTrainingPipeline.ps1`** | 智能特征信号模型训练一键触发流水线 | Python 3, PyTorch | 无特殊参数。自动检查特征库、触发 Python 训练脚本并归档产物。 |
| **`Run-ModelRollbackDrill.ps1`** | 智能模型故障热回滚与版本一致性校验演练 | pgvector, Redis | `-RollbackVersion` (版本号)。一键从 `pgvector` 热回滚历史特征召回模型。 |
| **`Test-K8sProductionReadiness.ps1`** | Kubernetes 生产级就绪度与配置合规性审计 | kubectl, Helm | `-Context` (集群上下文)。核对 CPU 限制、非特权 Port 映射与存储卷绑定。 |
| **`Collect-DockerDesktopWslUsage.ps1`** | 收集 Docker WSL 内核物理磁盘与 CPU 资源占用情况 | WSL2 | 无特殊参数。定时上报资源监控。 |
| **`Compact-DockerDesktopWslVhd.ps1`** | 自动收缩 Docker / Podman 虚拟硬盘文件，释放空间 | WSL2, diskpart | 无特殊参数。防宿主机磁盘撑爆自愈。 |
| **`Run-DockerSafeCleanup.ps1`** | 安全清理无用悬空镜像与临时卷挂载，防止误删 | Podman / Docker | 无特殊参数。清理孤儿网络与缓存。 |

---

### 🚀 核心演练脚本典型使用指南

#### 1. 一键冷启动自愈门禁 (`Run-LocalRuntimeGate.ps1`)
在全新部署或升级代码后，一键构建并拉起整个容器云平台，进行自动化连通性诊断：
```powershell
./deploy/scripts/Run-LocalRuntimeGate.ps1
```

#### 2. 中间件故障注入演练 (`Run-FaultInjectionDrill.ps1`)
物理掐断 ClickHouse 数据连接 30 秒，模拟断流，测试认知层 `Why-Engine` 自动进入本地 `TemplateNarrative` 模板降级的自愈能力：
```powershell
./deploy/scripts/Run-FaultInjectionDrill.ps1 -Target "clickhouse" -FailureDuration 30
```

#### 3. 幂等性与重放演练 (`Run-ReplayIdempotenceDrill.ps1`)
连续重放 5000 条包含重复时间戳和成交额的 K 线流，断言平台绝对不引发二次虚假预警：
```powershell
./deploy/scripts/Run-ReplayIdempotenceDrill.ps1 -Topic "kline-events" -SampleCount 5000
```

---

## 2. Python 智能特征与信号模型工具 (tools/model/)

这些工具主要负责 30 维手工量化特征信号的离线训练、评估、回测验证以及生产级特征矩阵的格式导出。

### 📋 工具资产清单

| Python 脚本文件名 | 业务职责与功能 | 核心依赖 | 核心参数及说明 |
| :--- | :--- | :--- | :--- |
| **`train_signal_model.py`** | 提取 30 维量化指标并训练 XGBoost/PyTorch 分类回归模型 | `pandas`, `xgboost`, `scikit-learn` | `--epochs` (训练轮数), `--lr` (学习率), `--output_dir` (导出路径)。支持保存模型为 ONNX 格式。 |
| **`verify_signal_model.py`** | 在过去 90 天的历史大级别波动场景上回测并验证模型 | `numpy`, `matplotlib` | `--model_path` (模型路径), `--test_data` (测试集)。生成 Precision/Recall 曲线。 |
| **`generate_signal_model.py`** | 快速生成模拟特征信号矩阵，供本地 Mock 及 E2E 稳定性评测使用 | `numpy` | `--num_samples` (生成样本数), `--noise` (高斯噪声系数)。生成合规特征 JSON 文件。 |

---

### 🚀 智能模型训练与校验工作流

当市场结构发生改变，需要重新更新认知层的历史召回库（Case Library）特征向量时，执行以下工作流：

#### 步骤 1：安装前置 Python 依赖
```bash
pip install -r tools/model/requirements.txt
```

#### 步骤 2：训练最新的 30 维量化特征信号分类器
指定在 `tools/model/output/` 导出训练完备的 ONNX 模型和特征权重配置文件：
```bash
python tools/model/train_signal_model.py --epochs 100 --lr 0.005 --output_dir ./tools/model/output/
```

#### 步骤 3：对新模型进行 90 天历史回测审计
验证模型 Precision 能否稳定在 $85\%$ 以上，以满足出厂要求：
```bash
python tools/model/verify_signal_model.py --model_path ./tools/model/output/best_model.onnx --test_data ./tools/model/output/test_metrics.csv
```
