import json
import logging
import re
from decimal import Decimal, InvalidOperation

from crypto_cognition_sidecar.llm.completion import complete_llm
from crypto_cognition_sidecar.llm.errors import LlmUnavailableError
from crypto_cognition_sidecar.llm.schemas import LlmPurpose

logger = logging.getLogger("cep.cep_compiler")


class CepRuleCompiler:
    _SAFE_IDENTIFIER = re.compile(r"^[A-Za-z][A-Za-z0-9_-]{0,63}$")
    _MAX_THRESHOLD = Decimal("1000000000000000000")
    _SUPPORTED_INTERVALS = {"1m", "5m", "15m", "1h"}
    _CONDITION_OPERATORS = {
        "PRICE_SPIKE": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
        "PRICE_DROP": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
        "VOLATILITY_ANOMALY": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
        "VOLUME_ANOMALY": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
        "PRICE_ABOVE": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
        "PRICE_BELOW": {"LESS_THAN", "LESS_THAN_OR_EQUAL"},
    }

    @staticmethod
    def _normalize_symbol(value: str) -> str:
        """使用与 Java CepRuleDefinition 相同的 BASE-QUOTE 规范化。"""
        symbol = str(value or "").strip().upper().replace("_", "-").replace("/", "-")
        if "-" not in symbol:
            for quote in ("USDT", "USDC", "BUSD", "TUSD", "DAI", "BTC", "ETH"):
                if symbol.endswith(quote) and len(symbol) > len(quote):
                    symbol = f"{symbol[: -len(quote)]}-{quote}"
                    break
        return symbol

    def _clean_json_response(self, content: str) -> str:
        if not content:
            return "{}"
        cleaned = content.strip()
        if cleaned.startswith("```"):
            # 去除模型可能返回的 ```json ... ``` 代码块包装。
            pattern = re.compile(r"^```[a-zA-Z]*\s*(.*?)\s*```$", re.DOTALL)
            match = pattern.match(cleaned)
            if match:
                cleaned = match.group(1).strip()
        return cleaned

    async def compile(self, natural_language: str, default_symbol: str) -> str:
        logger.info(
            "开始编译自然语言 Flink CEP 规则: naturalLanguageLength=%d, symbol=%s",
            len(str(natural_language or "")),
            default_symbol,
        )

        # 1. 定义 Few-shot prompts
        system_prompt = (
            "你是一个严格的复杂事件规则编译器。\n"
            "你的唯一任务是把数字资产行情规则翻译成受约束的 JSON 中间表达；当前 IR 用于历史 dry-run，不代表已经热注入 Flink。\n\n"
            "### 事件规则 JSON IR 规范：\n"
            "输出的 JSON 结构必须包含以下字段：\n"
            "- `ruleName`: 规则中文描述简称\n"
            '- `symbol`: 交易对标识（例如 "BTCUSDT"，若输入未提及，请使用注入的默认值）\n'
            "- `interval`: K 线周期，只能是 `1m`、`5m`、`15m` 或 `1h`；未明确指定时使用 `1m`\n"
            "- `windowSizeMinutes`: 复杂事件序列允许发生的最大滑动窗口时间（单位：分钟，必须为整数。例如：5分钟内、10分钟内，若未说明则默认为 10）\n"
            "- `steps`: 触发链的有序步骤列表，每个步骤包含：\n"
            '  - `patternName`: 状态机节点名称（如 "first", "second", "current" 等）\n'
            "  - `conditionType`: 观测指标类型，可选值为: `PRICE_SPIKE`（暴涨）, `PRICE_DROP`（暴跌）, `VOLATILITY_ANOMALY`（振幅异常）, `VOLUME_ANOMALY`（放量异常）, `PRICE_ABOVE`（价格高于）, `PRICE_BELOW`（价格低于）\n"
            "  - `operator`: 比较符，可选：`GREATER_THAN`, `LESS_THAN`, `GREATER_THAN_OR_EQUAL`, `LESS_THAN_OR_EQUAL`\n"
            "  - `value`: 具体的判定阈值数值（如价格数值、或者是百分比 2.0% 或 3 倍）\n\n"
            "### 示例 1：\n"
            '输入: "当 BTC 突破 60000 且 5分钟内成交量暴涨 3 倍以上时通知我"\n'
            "输出 JSON:\n"
            "{\n"
            '  "ruleName": "BTC价格突破6万且5分钟放量突破",\n'
            '  "symbol": "BTCUSDT",\n'
            '  "interval": "1m",\n'
            '  "windowSizeMinutes": 5,\n'
            '  "steps": [\n'
            "    {\n"
            '      "patternName": "prev",\n'
            '      "conditionType": "PRICE_ABOVE",\n'
            '      "operator": "GREATER_THAN",\n'
            '      "value": "60000"\n'
            "    },\n"
            "    {\n"
            '      "patternName": "current",\n'
            '      "conditionType": "VOLUME_ANOMALY",\n'
            '      "operator": "GREATER_THAN_OR_EQUAL",\n'
            '      "value": "3.0"\n'
            "    }\n"
            "  ]\n"
            "}\n\n"
            "### 强约束约束条件：\n"
            "1. 输出只能包含一个合法的单行或多行标准 JSON 字符串，严禁输出任何 markdown 解释或多余前缀！\n"
            "2. 提取的 `windowSizeMinutes` 必须转换为纯数字（分钟单位）。\n"
            "3. 解析出的 symbol 必须统一为大写。"
            "4. `PRICE_DROP` 的观测值是正数跌幅百分比，必须使用 `GREATER_THAN` 或 `GREATER_THAN_OR_EQUAL`。"
            "5. `PRICE_SPIKE`、振幅和放量同样使用大于类比较符；`PRICE_BELOW` 使用小于类比较符。"
            "6. `steps` 当前必须包含一到两个步骤，与历史 dry-run 能力保持一致。"
            "7. `interval` 与 `windowSizeMinutes` 含义不同：前者是单根 K 线周期，后者是事件序列最大跨度。"
        )

        user_message = f'默认交易对为: {default_symbol}\n请将以下自然语言翻译为 Flink CEP JSON IR:\n"{natural_language}"'

        try:
            llm_response = await complete_llm(
                system_prompt=system_prompt,
                user_message=user_message,
                max_tokens=2000,
                temperature=0.1,
                purpose=LlmPurpose.NL_TO_RULE,
            )
            raw_json = self._clean_json_response(llm_response.content)

            # 2. 解析 JSON 并执行强制性滑窗大小校验 (Guard)
            root = json.loads(raw_json)
            self._validate_rule(root)
            window_size_minutes = root["windowSizeMinutes"]

            logger.info(
                f"Flink CEP Rule 编译解析成功: ruleName={root.get('ruleName', '未知')}, windowSizeMinutes={window_size_minutes} 分钟"
            )

            if int(window_size_minutes) > 1440:
                logger.error(
                    f"Flink CEP 规则编译被拦截: 滑动窗口为 {window_size_minutes} 分钟, 超过硬限制 1440 分钟(24小时)!"
                )
                raise ValueError("规则滑动窗口最大不得超过 24 小时，防止 Flink 集群状态爆炸")

            # 返回字段顺序和格式稳定的 JSON 字符串。
            return json.dumps(root, ensure_ascii=False)

        except LlmUnavailableError:
            # 无模型时只编译明确支持的简单规则；不再返回伪造的固定 BTC 阈值。
            root = self._compile_deterministic(natural_language, default_symbol)
            self._validate_rule(root)
            return json.dumps(root, ensure_ascii=False)
        except json.JSONDecodeError as e:
            # C-08：模型回答不是 JSON 是模型的问题，不是用户输入错误；JSONDecodeError 是 ValueError 的子类，
            # 必须在下面的 ValueError 分支之前接住，否则会被当作 400 返回。改走确定性编译，无法识别时照样拒绝。
            logger.warning(
                "CEP compiler LLM answer is not JSON, using the deterministic compiler: position=%d, length=%d",
                e.pos,
                len(raw_json),
            )
            root = self._compile_deterministic(natural_language, default_symbol)
            self._validate_rule(root)
            return json.dumps(root, ensure_ascii=False)
        except ValueError as e:
            raise e
        except Exception as e:
            logger.error(
                "解析编译出的 CEP JSON IR 发生异常: rawContentLength=%d",
                len(raw_json) if "raw_json" in locals() else 0,
                exc_info=True,
            )
            raise RuntimeError(f"大模型编译 JSON IR 格式错乱，原因为: {str(e)}") from e

    def _compile_deterministic(self, natural_language: str, default_symbol: str) -> dict:
        """把有限、无歧义的中英文规则编译为同一 IR；无法识别时拒绝猜测。"""
        text = str(natural_language or "").strip()
        symbol_match = re.search(r"\b([A-Za-z]{2,12}[-_]?(?:USDT|USDC|USD|BTC))\b", text, re.I)
        symbol = self._normalize_symbol(symbol_match.group(1) if symbol_match else default_symbol)
        if not re.fullmatch(r"[A-Z0-9]{1,20}-[A-Z0-9]{1,20}", symbol):
            raise ValueError("无法从规则中确定安全的交易对")

        window_match = re.search(r"(\d{1,4})\s*(?:分钟|分|min(?:ute)?s?|m)\b", text, re.I)
        window = int(window_match.group(1)) if window_match else 10
        steps: list[dict[str, str]] = []
        volume_match = re.search(
            r"(?:volume|成交量|放量)[^\d]{0,24}(\d+(?:\.\d+)?)\s*(?:x|倍)", text, re.I
        )
        if volume_match:
            steps.append(
                {
                    "patternName": "volume",
                    "conditionType": "VOLUME_ANOMALY",
                    "operator": "GREATER_THAN_OR_EQUAL",
                    "value": volume_match.group(1),
                }
            )

        price_match = re.search(
            r"(?:above|break(?:s|out)?|高于|突破|超过)[^\d]{0,16}(\d+(?:\.\d+)?)", text, re.I
        )
        drop_match = re.search(r"(?:drop|跌|下跌|跌幅)[^\d]{0,16}(\d+(?:\.\d+)?)\s*%?", text, re.I)
        spike_match = re.search(
            r"(?:spike|surge|涨|上涨|暴涨)[^\d]{0,16}(\d+(?:\.\d+)?)\s*%?", text, re.I
        )
        if price_match:
            steps.append(
                {
                    "patternName": "price",
                    "conditionType": "PRICE_ABOVE",
                    "operator": "GREATER_THAN_OR_EQUAL",
                    "value": price_match.group(1),
                }
            )
        elif drop_match:
            steps.append(
                {
                    "patternName": "drop",
                    "conditionType": "PRICE_DROP",
                    "operator": "GREATER_THAN_OR_EQUAL",
                    "value": drop_match.group(1),
                }
            )
        elif spike_match:
            steps.append(
                {
                    "patternName": "spike",
                    "conditionType": "PRICE_SPIKE",
                    "operator": "GREATER_THAN_OR_EQUAL",
                    "value": spike_match.group(1),
                }
            )
        if not steps:
            raise ValueError("当前规则超出无 LLM 确定性编译范围，请配置 LLM 或使用受支持条件")
        if len(steps) > 2:
            steps = steps[:2]
        return {
            "ruleName": text[:160],
            "symbol": symbol,
            "interval": "1m",
            "windowSizeMinutes": window,
            "steps": steps,
        }

    def _validate_rule(self, root: object) -> None:
        if not isinstance(root, dict):
            raise ValueError("规则 JSON 根节点必须是对象")

        allowed_root_fields = {
            "ruleId",
            "ruleVersion",
            "ruleName",
            "symbol",
            "interval",
            "windowSizeMinutes",
            "steps",
        }
        unknown_root_fields = set(root) - allowed_root_fields
        if unknown_root_fields:
            raise ValueError(f"规则包含不支持的顶层字段: {sorted(unknown_root_fields)}")

        rule_name_value = root.get("ruleName")
        symbol_value = root.get("symbol")
        if not isinstance(rule_name_value, str) or not 1 <= len(rule_name_value.strip()) <= 160:
            raise ValueError("ruleName 必须包含 1 到 160 个字符")
        if not isinstance(symbol_value, str):
            raise ValueError("symbol 必须是安全的交易对标识")
        symbol = self._normalize_symbol(symbol_value)
        if not re.fullmatch(r"[A-Z0-9]{1,20}-[A-Z0-9]{1,20}", symbol):
            raise ValueError("symbol 必须是安全的交易对标识")
        root["symbol"] = symbol
        interval = str(root.get("interval", "1m")).lower()
        if interval not in self._SUPPORTED_INTERVALS:
            raise ValueError("interval 必须是 1m、5m、15m 或 1h")
        root["interval"] = interval
        for field, pattern in (
            ("ruleId", self._SAFE_IDENTIFIER),
            ("ruleVersion", re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")),
        ):
            if field in root and (
                not isinstance(root[field], str) or not pattern.fullmatch(root[field])
            ):
                raise ValueError(f"{field} 不是安全标识")

        try:
            raw_window_size = root.get("windowSizeMinutes", 10)
            if isinstance(raw_window_size, bool):
                raise ValueError("boolean is not an integer")
            window_size_number = float(raw_window_size)
            if not window_size_number.is_integer():
                raise ValueError("fractional value")
            window_size_minutes = int(window_size_number)
        except (TypeError, ValueError) as exc:
            raise ValueError("windowSizeMinutes 必须是整数") from exc
        if not 1 <= window_size_minutes <= 1440:
            raise ValueError("规则滑动窗口必须在 1 到 1440 分钟之间")
        root["windowSizeMinutes"] = window_size_minutes

        steps = root.get("steps")
        if not isinstance(steps, list) or not 1 <= len(steps) <= 2:
            raise ValueError("规则必须包含一到两个有序步骤")
        pattern_names: set[str] = set()
        for index, step in enumerate(steps):
            if not isinstance(step, dict):
                raise ValueError(f"steps[{index}] 必须是对象")
            allowed_step_fields = {"patternName", "conditionType", "operator", "value"}
            unknown_step_fields = set(step) - allowed_step_fields
            if unknown_step_fields:
                raise ValueError(f"steps[{index}] 包含不支持的字段: {sorted(unknown_step_fields)}")
            pattern_name = step.get("patternName")
            if not isinstance(pattern_name, str) or not self._SAFE_IDENTIFIER.fullmatch(
                pattern_name
            ):
                raise ValueError(f"steps[{index}] patternName 不安全")
            if pattern_name in pattern_names:
                raise ValueError(f"steps[{index}] patternName 重复")
            pattern_names.add(pattern_name)
            condition = str(step.get("conditionType", "")).strip().upper()
            operator = str(step.get("operator", "")).strip().upper()
            step["conditionType"] = condition
            step["operator"] = operator
            allowed = self._CONDITION_OPERATORS.get(condition)
            if allowed is None:
                raise ValueError(f"steps[{index}] conditionType 不受支持: {condition}")
            if operator not in allowed:
                raise ValueError(f"steps[{index}] 的 {condition} 不允许使用比较符 {operator}")
            try:
                value = Decimal(str(step.get("value")))
            except (InvalidOperation, TypeError, ValueError) as exc:
                raise ValueError(f"steps[{index}] value 必须是有限数值") from exc
            normalized = value.normalize()
            decimal_places = max(0, -normalized.as_tuple().exponent)
            if (
                not value.is_finite()
                or value < 0
                or value > self._MAX_THRESHOLD
                or len(normalized.as_tuple().digits) > 38
                or decimal_places > 18
            ):
                raise ValueError(f"steps[{index}] value 必须非负、最多 18 位小数且不大于 1e18")
