import pathlib

import onnx
from onnx import TensorProto, helper


FEATURE_PREPROCESSING_VERSION = "signal-feature-preprocess-v2"
FEATURE_NAMES = ["normalizedRsi", "normalizedMacd", "normalizedVol", "trendBias"]
LINEAR_WEIGHTS = [0.6, 0.9, -0.3, 1.0]


def build_model():
    input_tensor = helper.make_tensor_value_info("features", TensorProto.FLOAT, [1, 4])
    output_tensor = helper.make_tensor_value_info("score", TensorProto.FLOAT, [1, 1])

    weights = helper.make_tensor(
        "linear_weight",
        TensorProto.FLOAT,
        dims=[4, 1],
        vals=LINEAR_WEIGHTS,
    )
    bias = helper.make_tensor(
        "linear_bias",
        TensorProto.FLOAT,
        dims=[1],
        vals=[0.0],
    )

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
        producer_name="crypto-bootstrap",
        opset_imports=[helper.make_opsetid("", 17)],
    )
    model.ir_version = 9
    helper.set_model_props(model, {
        "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
        "featureNames": ",".join(FEATURE_NAMES),
    })
    onnx.checker.check_model(model)
    return model


def main():
    repo_root = pathlib.Path(__file__).resolve().parents[2]
    target = repo_root / "crypto-api-service" / "src" / "main" / "resources" / "models" / "signal_model.onnx"
    target.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(build_model(), target)
    print(f"wrote {target}")


if __name__ == "__main__":
    main()
