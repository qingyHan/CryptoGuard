"""Python 独占 CEP 编译：原句约束先解析，模型输出再按同一约束核对。"""

import json
import logging
import re

from crypto_cognition_sidecar.config import get_settings
from crypto_cognition_sidecar.llm.completion import complete_llm
from crypto_cognition_sidecar.llm.errors import LlmUnavailableError
from crypto_cognition_sidecar.llm.schemas import LlmPurpose
from crypto_cognition_sidecar.observability.metrics import (
    CepCompilationPath,
    CepCompilationReason,
    record_cep_compilation,
)

from .contracts import INTERVAL_MINUTES, normalize_symbol, validate_rule
from .language import CepLanguage, UnsupportedCepSyntaxError

logger = logging.getLogger(__name__)


class CepCompilerUnavailableError(RuntimeError):
    """模型不可用，或未产生符合输入含义的受约束 IR。"""


class CepRuleCompiler:
    async def compile(self, natural_language: str, default_symbol: str | None) -> str:
        settings = get_settings().cep
        try:
            language = CepLanguage.parse(
                natural_language.strip(),
                default_symbol if default_symbol is not None else settings.default_symbol,
                settings.default_sequence_window_minutes,
            )
            try:
                rule = language.deterministic_rule()
            except UnsupportedCepSyntaxError:
                rule = await self._compile_model(language)
                path = CepCompilationPath.MODEL
            else:
                path = CepCompilationPath.DETERMINISTIC
        except ValueError:
            record_cep_compilation(CepCompilationPath.FAILED, CepCompilationReason.INPUT_INVALID)
            raise
        record_cep_compilation(path, CepCompilationReason.NONE)
        logger.info(
            "CEP compilation completed: path=%s, schema_version=%d, steps=%d",
            path,
            rule["schemaVersion"],
            len(rule["steps"]),
        )
        return json.dumps(rule, ensure_ascii=False)

    @staticmethod
    def _json_object(content: str) -> dict:
        cleaned = content.strip()
        fenced = re.fullmatch(r"```(?:json)?\s*(.*?)\s*```", cleaned, re.S | re.I)
        if fenced:
            cleaned = fenced.group(1)

        def unique(pairs):
            result = {}
            for key, value in pairs:
                if key in result:
                    raise ValueError("模型返回了重复 JSON 字段")
                result[key] = value
            return result

        return validate_rule(json.loads(cleaned, object_pairs_hook=unique))

    async def _compile_model(self, language: CepLanguage) -> dict:
        text = language.text
        symbol = language.symbol
        sequence_window = language.sequence_window_minutes
        example = {
            "schemaVersion": 2,
            "ruleName": "累计涨幅且放量",
            "symbol": normalize_symbol(symbol),
            "interval": language.interval,
            "steps": [
                {
                    "patternName": "trigger",
                    "conditions": [
                        {
                            "conditionType": "PRICE_SPIKE",
                            "operator": "GREATER_THAN",
                            "value": "1",
                            "observationWindowMinutes": INTERVAL_MINUTES[language.interval],
                        },
                        {
                            "conditionType": "VOLUME_ANOMALY",
                            "operator": "GREATER_THAN_OR_EQUAL",
                            "value": "2",
                            "observationWindowMinutes": INTERVAL_MINUTES[language.interval],
                        },
                    ],
                }
            ],
        }
        prompt = (
            "将用户完整规则编译为 CEP IR v2，只输出 JSON，不得丢条件或猜测无法表达的逻辑。"
            "根字段 schemaVersion=2、ruleName、symbol(BASE-QUOTE)、interval(1m/5m/15m/1h)、steps。"
            "每步含 patternName 和 conditions（且表示同一时点全部满足）；然后/随后才产生先后步骤。"
            "最多两步，每步最多两个条件。两步必须有 sequenceWindowMinutes，单步禁止该字段。"
            "每个条件含 conditionType、operator、value（十进制字符串）。"
            "PRICE_SPIKE/PRICE_DROP 表示过去 observationWindowMinutes 完整窗首开盘至末收盘的正涨/跌百分比；"
            "VOLATILITY_ANOMALY 为整窗振幅百分比，VOLUME_ANOMALY 为当前整窗量除以前一个紧邻等长窗量。"
            "这四类必须指定 observationWindowMinutes，未指定时为一根周期。"
            "PRICE_ABOVE/PRICE_BELOW 只比较收盘价，禁止观察窗。仅 PRICE_BELOW 使用 LESS_THAN/LESS_THAN_OR_EQUAL，"
            "其他条件使用 GREATER_THAN/GREATER_THAN_OR_EQUAL；注意严格或包含边界。"
            "窗口都是1..1440整数分钟，观察窗须为周期整数倍；不支持时拒绝输出规则。"
            f"本条数据周期为 {language.interval}，序列时限为 {sequence_window if sequence_window is not None else '不适用（单步）'}。组内保持输入条件顺序。示例：{json.dumps(example, ensure_ascii=False)}"
        )
        try:
            response = await complete_llm(
                system_prompt=prompt,
                user_message=f"默认交易对：{symbol}\n规则：{text}",
                max_tokens=2000,
                temperature=0.1,
                purpose=LlmPurpose.NL_TO_RULE,
            )
            rule = self._json_object(response.content)
            language.validate_model(rule)
            return rule
        except LlmUnavailableError as exc:
            record_cep_compilation(
                CepCompilationPath.FAILED, CepCompilationReason.MODEL_UNAVAILABLE
            )
            logger.warning("CEP compilation unavailable: reason=llm_unavailable")
            raise CepCompilerUnavailableError("CEP 编译服务暂时不可用") from exc
        except (ValueError, TypeError, AttributeError) as exc:
            record_cep_compilation(
                CepCompilationPath.FAILED, CepCompilationReason.INVALID_MODEL_RULE
            )
            logger.warning("CEP compilation unavailable: reason=invalid_model_rule")
            raise CepCompilerUnavailableError("CEP 编译结果无法通过契约校验") from exc
        except Exception as exc:
            record_cep_compilation(CepCompilationPath.FAILED, CepCompilationReason.CALL_FAILED)
            logger.warning("CEP compilation unavailable: reason=model_call_failed")
            raise CepCompilerUnavailableError("CEP 编译服务暂时不可用") from exc
