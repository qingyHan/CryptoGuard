---
name: backtest-verify
description: 验证回测引擎的计算正确性和策略实现的金融逻辑准确性
---

# 回测引擎正确性验证 Skill

## 目标
以量化金融工程师视角，验证回测引擎所有计算逻辑的正确性。

## 执行步骤

### Step 1: 指标公式验证

1. 查看 `BacktestService.java` 中的 `calculateBacktestMetrics` 方法完整代码
2. 逐个验证以下指标：

| 指标 | 正确公式 | 检查要点 |
|---|---|---|
| **Sharpe Ratio** | `(avgReturn - Rf) / stdDev × √(periodsPerYear)` | 是否扣减无风险利率？是否年化？ |
| **Sortino Ratio** | `(avgReturn - Rf) / downsideDev × √(periodsPerYear)` | 下行偏差是否仅使用负收益？ |
| **Calmar Ratio** | `annualizedReturn / maxDrawdown` | 年化收益是否正确计算？ |
| **Max Drawdown** | `max(peak - trough) / peak` | 是否使用 peak-to-trough 算法？ |
| **Profit Factor** | `grossProfit / |grossLoss|` | 分母为 0 时如何处理？ |
| **Win Rate** | `winningTrades / totalTrades` | 是否仅计算已平仓交易？ |
| **年化收益** | `(1 + totalReturn)^(365/days) - 1` | 是否根据实际时段年化？ |

### Step 2: 交易模拟验证

3. 检查买入逻辑：
   - 手续费是否正确扣减？`cost = price × qty × (1 + feeRate)`
   - 滑点是否正确应用？`executionPrice = price × (1 + slippage)`
   - 仓位大小限制是否生效？`qty = (cash × positionSize) / executionPrice`

4. 检查卖出逻辑：
   - 手续费是否正确扣减？`proceeds = price × qty × (1 - feeRate)`
   - 利润计算是否包含手续费？`profit = proceeds - cost - buyFee - sellFee`

5. 检查策略信号：
   - MACD 金叉/死叉判定逻辑是否正确？
   - RSI 超买/超卖阈值是否正确应用？
   - 是否存在前瞻偏差（使用了未来数据）？

### Step 3: 边界条件验证

6. 检查以下边界场景的处理：
   - `klines` 为空或长度不足策略所需最小窗口
   - 价格为 0 或 null
   - BigDecimal 除法的 `RoundingMode` 是否全部指定
   - 时间范围覆盖跨日/跨月/跨年
   - 同一根K线上同时触发买入和卖出

### Step 4: 可重现性验证

7. 检查以下条件是否满足：
   - 相同参数 + 相同数据 → 相同结果？（是否有随机因素？）
   - RunID 是否全局唯一？
   - DataVersion 哈希是否包含足够的输入维度？

## 输出格式

```markdown
## 回测引擎验证报告

### 指标公式检查
| 指标 | 状态 | 问题 | 修正公式 |
|---|---|---|---|
| Sharpe | ❌ | 未年化 | `(avg-Rf)/std × √252` |

### 交易模拟检查
| 环节 | 状态 | 问题 |
|---|---|---|
| 买入手续费 | ✅ | - |

### 边界条件检查
| 场景 | 状态 | 处理方式 |
|---|---|---|
| 空数据 | ✅ | 返回空结果 |
```
