import json
import logging
import re

from crypto_cognition_sidecar.llm.completion import complete_llm
from crypto_cognition_sidecar.llm.schemas import LlmPurpose

logger = logging.getLogger("cep.cep_compiler")


class CepRuleCompiler:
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
            f"开始编译自然语言 Flink CEP 规则: naturalLanguage='{natural_language}', symbol={default_symbol}"
        )

        # 1. 定义 Few-shot prompts
        system_prompt = (
            "你是一个高精密 Flink CEP (Complex Event Processing) 规则编译器。\n"
            "你的唯一任务是把用户输入的关于数字资产行情、成交量、价格变动等自然语言描述，翻译成用于 Flink CEP 热注入的标准 JSON 中间表达 (JSON IR)。\n\n"
            "### Flink CEP JSON IR 规范：\n"
            "输出的 JSON 结构必须包含以下字段：\n"
            "- `ruleName`: 规则中文描述简称\n"
            '- `symbol`: 交易对标识（例如 "BTCUSDT"，若输入未提及，请使用注入的默认值）\n'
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
            window_size_minutes = root.get("windowSizeMinutes", 10)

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

        except ValueError as e:
            raise e
        except Exception as e:
            logger.error(
                f"解析编译出的 CEP JSON IR 发生异常. rawContent='{raw_json if 'raw_json' in locals() else ''}'",
                exc_info=True,
            )
            raise RuntimeError(f"大模型编译 JSON IR 格式错乱，原因为: {str(e)}") from e
