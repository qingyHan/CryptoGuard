# ML Signal Models

Place ONNX model files in this directory.

## Expected file: `signal_model.onnx`

**Purpose**: Canary-track price signal inference  
**Input**:  `features` — shape `[1, 4]` float32  
**Output**: `score`    — shape `[1, 1]` float32 (sigmoid probability, higher = bullish)

### Feature vector schema (v1)

| index | name           | formula                       | range    |
|-------|----------------|-------------------------------|----------|
| 0     | normalized RSI | `(rsi - 50) / 50`             | [-1, 1]  |
| 1     | normalized MACD| `tanh(macd / 2)`              | [-1, 1]  |
| 2     | normalized Vol | `tanh(vol / 1000)`            | [0,  1]  |
| 3     | trend bias     | UP=+0.3 / DOWN=-0.3 / else=0  | {-0.3, 0, +0.3} |

### Training (example — PyTorch → ONNX export)

```python
import torch
import torch.onnx

class SignalModel(torch.nn.Module):
    def __init__(self):
        super().__init__()
        self.net = torch.nn.Sequential(
            torch.nn.Linear(4, 16),
            torch.nn.ReLU(),
            torch.nn.Linear(16, 8),
            torch.nn.ReLU(),
            torch.nn.Linear(8, 1),
            torch.nn.Sigmoid(),
        )
    def forward(self, x):
        return self.net(x)

model = SignalModel()
dummy = torch.zeros(1, 4)
torch.onnx.export(
    model, dummy, "signal_model.onnx",
    input_names=["features"],
    output_names=["score"],
    dynamic_axes={"features": {0: "batch"}, "score": {0: "batch"}},
    opset_version=17,
)
```

### Deployment

1. Train the model on labeled `(feature_vector → signal)` data.
2. Export to `signal_model.onnx` using the script above.
3. Copy to `crypto-api-service/src/main/resources/models/signal_model.onnx`.
4. Rebuild the service — `OnnxInferenceService` will auto-detect and load the model on startup.
5. Verify with: `GET /actuator/health` (the service will log "ONNX model loaded from …").

When the file is absent the canary track falls back to the rule-based nonlinear score — no code change needed.
