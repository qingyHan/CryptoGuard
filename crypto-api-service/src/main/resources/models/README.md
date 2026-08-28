# 信号模型工件

Python Sidecar 执行已批准的 JSON 线性模型，API 服务只负责发送事实快照并校验返回身份。
没有合格候选工件或 Sidecar 不可用时，系统只发布确定性规则基线，不把规则打分伪装成候选模型结果。

## `signal_model.json`

- `featurePreprocessingVersion` 必须为 `signal-feature-preprocess`。
- `modelFamily` 必须为 `logistic_regression`；标签契约固定为 `positiveLabel=UP`、`negativeLabel=DOWN`。
- `featureNames` 的顺序必须为 `normalizedRsi`、`normalizedMacdRatio`、`normalizedRealizedVolatility`、`trendBias`。
- `linearWeights` 和 `bias` 定义 `sigmoid(bias + Σ(weight[i] * feature[i]))`。
- `version`、特征顺序和 SHA-256 必须与模型注册表一致。

在线预处理由 Python `models/inference.py` 统一实现；Java 只传递命名的原始模型特征和冻结摘要。
RSI 使用 `sigmoid((rsi14 - 50) / 20)`，MACD 使用 `tanh(macdRatio / 0.005)`，
波动率使用有界压缩，趋势使用 `-0.5/0/+0.5`。

## 训练与校验

```bash
python tools/model/train_signal_model.py --source clickhouse --symbols BTC-USDT,ETH-USDT
python tools/model/verify_signal_model.py --strict
```

训练脚本输出 `signal_model.json` 和 `model_registry_manifest.json`。`synthetic` 或 bootstrap 数据只能用于本地冒烟，
清单必须保持 `promotionEligible=false`，不能进入生产晋升。
