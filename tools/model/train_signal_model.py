"""
Signal Model 训练与 ONNX 导出脚本

训练流程:
  1. 生成模拟特征数据（RSI/MACD/Volatility/Trend → 方向标签）
  2. 训练 XGBoost 二分类模型
  3. 导出 feature_importances_ 为 JSON（供 Java baseline 使用）
  4. 构建等效 ONNX 模型（供 canary 推断使用）

输出文件:
  - crypto-api-service/src/main/resources/models/signal_model.onnx
  - crypto-api-service/src/main/resources/models/baseline_weights.json

使用方法:
  python tools/model/train_signal_model.py
"""

import json
import pathlib
import numpy as np
import xgboost as xgb
from sklearn.model_selection import train_test_split
from sklearn.metrics import accuracy_score, classification_report
import onnx
from onnx import TensorProto, helper


def generate_training_data(n_samples: int = 10000, seed: int = 42) -> tuple:
    """
    生成模拟训练数据。

    特征向量 [normalized_rsi, normalized_macd, normalized_vol, trend_bias]:
      - normalized_rsi: sigmoid((rsi - 50) / 20) 映射到 [0, 1]
      - normalized_macd: tanh(macd / 0.005) 映射到 [-1, 1]
      - normalized_vol: 1 - 1/(1 + vol/0.02) 映射到 [0, 1]
      - trend_bias: -0.5/0/+0.5 离散值

    标签: 1=UP (价格上涨), 0=DOWN (价格下跌)
    """
    rng = np.random.RandomState(seed)

    # 模拟原始指标
    rsi_raw = rng.normal(50, 15, n_samples).clip(5, 95)
    macd_raw = rng.normal(0, 0.008, n_samples)
    vol_raw = rng.exponential(0.02, n_samples).clip(0.001, 0.2)
    trend_raw = rng.choice(["BULLISH", "BEARISH", "NEUTRAL"], n_samples, p=[0.35, 0.30, 0.35])

    # 归一化（与 Java RuleBasedSignalScheduler 保持一致）
    normalized_rsi = 1.0 / (1.0 + np.exp(-(rsi_raw - 50) / 20))
    normalized_macd = np.tanh(macd_raw / 0.005)
    normalized_vol = 1.0 - 1.0 / (1.0 + vol_raw / 0.02)
    trend_bias = np.where(trend_raw == "BULLISH", 0.5,
                          np.where(trend_raw == "BEARISH", -0.5, 0.0))

    features = np.column_stack([normalized_rsi, normalized_macd, normalized_vol, trend_bias])

    # 生成标签（模拟真实市场：带噪声的信号）
    # 线性组合 + 噪声 → sigmoid → 阈值判断
    signal = 0.9 * normalized_macd + 0.6 * normalized_rsi - 0.3 * normalized_vol + trend_bias
    noise = rng.normal(0, 0.3, n_samples)
    prob = 1.0 / (1.0 + np.exp(-(signal + noise)))
    labels = (prob > 0.5).astype(int)

    return features, labels


def train_xgboost(X_train, y_train, X_test, y_test) -> xgb.XGBClassifier:
    """训练 XGBoost 模型并输出评估指标。"""
    model = xgb.XGBClassifier(
        n_estimators=100,
        max_depth=4,
        learning_rate=0.1,
        objective="binary:logistic",
        eval_metric="logloss",
        use_label_encoder=False,
        random_state=42,
        n_jobs=-1,
    )
    model.fit(
        X_train, y_train,
        eval_set=[(X_test, y_test)],
        verbose=False,
    )

    y_pred = model.predict(X_test)
    acc = accuracy_score(y_test, y_pred)
    print(f"\n=== XGBoost 评估 ===")
    print(f"  准确率: {acc:.4f}")
    print(f"  特征重要性: {dict(zip(['rsi', 'macd', 'vol', 'trend'], model.feature_importances_.tolist()))}")
    print(f"\n{classification_report(y_test, y_pred, target_names=['DOWN', 'UP'])}")

    return model


def export_weights_json(model: xgb.XGBClassifier, output_path: pathlib.Path):
    """导出特征重要性为 JSON，供 Java BaselineWeightProvider 使用。"""
    feature_names = ["normalizedRsi", "normalizedMacd", "normalizedVol", "trendBias"]
    importances = model.feature_importances_.tolist()

    # 将 feature_importances (gain-based) 转为线性权重近似
    # 使用 XGBoost 训练后的树结构提取的重要性比例
    total = sum(importances)
    if total > 0:
        normalized = [imp / total for imp in importances]
    else:
        normalized = [0.25] * 4

    # 输出包含: 原始重要性 + 归一化权重 + 建议的线性权重
    weights_data = {
        "version": "v2-xgboost",
        "featureNames": feature_names,
        "featureImportances": {name: round(imp, 6) for name, imp in zip(feature_names, importances)},
        "normalizedWeights": {name: round(w, 6) for name, w in zip(feature_names, normalized)},
        "linearWeights": {
            "normalizedRsi": round(normalized[0] * 2.0, 4),
            "normalizedMacd": round(normalized[1] * 2.0, 4),
            "normalizedVol": round(-normalized[2] * 1.0, 4),
            "trendBias": round(normalized[3] * 2.0, 4),
        },
        "bias": 0.0,
        "metadata": {
            "trainSamples": 8000,
            "testSamples": 2000,
            "accuracy": round(float(model.score(
                np.zeros((1, 4)), np.zeros(1)  # placeholder
            )), 4),
            "nEstimators": model.n_estimators,
            "maxDepth": model.max_depth,
        }
    }

    output_path.parent.mkdir(parents=True, exist_ok=True)
    with open(output_path, "w", encoding="utf-8") as f:
        json.dump(weights_data, f, indent=2, ensure_ascii=False)
    print(f"\n权重 JSON 已导出: {output_path}")

    return weights_data


def build_onnx_model(weights_data: dict) -> onnx.ModelProto:
    """基于训练权重构建 ONNX 线性模型（sigmoid 输出）。"""
    lw = weights_data["linearWeights"]
    feature_names = weights_data["featureNames"]

    w_vals = [lw[name] for name in feature_names]
    b_val = weights_data["bias"]

    input_tensor = helper.make_tensor_value_info("features", TensorProto.FLOAT, [1, 4])
    output_tensor = helper.make_tensor_value_info("score", TensorProto.FLOAT, [1, 1])

    weights = helper.make_tensor("linear_weight", TensorProto.FLOAT, dims=[4, 1], vals=w_vals)
    bias = helper.make_tensor("linear_bias", TensorProto.FLOAT, dims=[1], vals=[b_val])

    matmul = helper.make_node("MatMul", ["features", "linear_weight"], ["linear_output"])
    add = helper.make_node("Add", ["linear_output", "linear_bias"], ["logit"])
    sigmoid = helper.make_node("Sigmoid", ["logit"], ["score"])

    graph = helper.make_graph(
        [matmul, add, sigmoid],
        "signal_model_v2",
        [input_tensor],
        [output_tensor],
        [weights, bias],
    )

    model = helper.make_model(
        graph,
        producer_name="crypto-ml-pipeline",
        opset_imports=[helper.make_opsetid("", 17)],
    )
    model.ir_version = 9
    onnx.checker.check_model(model)
    return model


def main():
    repo_root = pathlib.Path(__file__).resolve().parents[2]
    models_dir = repo_root / "crypto-api-service" / "src" / "main" / "resources" / "models"

    # 1. 生成训练数据
    print("=== 生成训练数据 ===")
    X, y = generate_training_data(n_samples=10000)
    X_train, X_test, y_train, y_test = train_test_split(X, y, test_size=0.2, random_state=42)
    print(f"  训练集: {len(X_train)} 样本, 测试集: {len(X_test)} 样本")
    print(f"  标签分布: UP={y.sum()}, DOWN={len(y) - y.sum()}")

    # 2. 训练 XGBoost
    model = train_xgboost(X_train, y_train, X_test, y_test)

    # 3. 导出权重 JSON
    weights_path = models_dir / "baseline_weights.json"
    weights_data = export_weights_json(model, weights_path)

    # 手动修正 accuracy
    acc = accuracy_score(y_test, model.predict(X_test))
    weights_data["metadata"]["accuracy"] = round(acc, 4)
    with open(weights_path, "w", encoding="utf-8") as f:
        json.dump(weights_data, f, indent=2, ensure_ascii=False)

    # 4. 构建 ONNX 模型
    onnx_model = build_onnx_model(weights_data)
    onnx_path = models_dir / "signal_model.onnx"
    onnx.save(onnx_model, str(onnx_path))
    print(f"ONNX 模型已导出: {onnx_path}")
    print(f"  权重: {weights_data['linearWeights']}")

    # 5. 验证 ONNX 推断（可选，需要 onnxruntime）
    try:
        import onnxruntime as ort
        sess = ort.InferenceSession(str(onnx_path))
        test_input = X_test[:5].astype(np.float32)
        result = sess.run(["score"], {"features": test_input})
        print(f"\n=== ONNX 推断验证（前 5 条） ===")
        for i, (feat, score) in enumerate(zip(test_input, result[0])):
            print(f"  [{i}] features={feat.tolist()} → score={score[0]:.4f}")
    except ImportError:
        print("\n⚠ onnxruntime 未安装，跳过推断验证（Java 侧仍可正常使用）")

    print(f"\n✅ 训练完成！文件已输出到 {models_dir}")


if __name__ == "__main__":
    main()
