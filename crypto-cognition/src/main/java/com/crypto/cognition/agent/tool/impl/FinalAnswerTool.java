package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 宣告智能体推理终止并汇报终局结论与动态 DSL 看板规格的工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class FinalAnswerTool extends AbstractTool {

    public FinalAnswerTool() {
        super(
                "final_answer",
                "表示推理已圆满终止。用于向用户或上层系统汇报终局建议、行动方向（BUY/SELL/HOLD）、置信度评分、推理陈述，并附带用于渲染可视化看板的动态 spec DSL JSON 字符串。",
                10,
                50,
                "{" +
                "  \"type\": \"object\"," +
                "  \"properties\": {" +
                "    \"action\": {\"type\": \"string\", \"enum\": [\"BUY\", \"SELL\", \"HOLD\"]}," +
                "    \"confidence\": {\"type\": \"number\", \"minimum\": 0.0, \"maximum\": 1.0}," +
                "    \"rationale\": {\"type\": \"string\"}," +
                "    \"view_spec_json\": {\"type\": \"string\"}" +
                "  }," +
                "  \"required\": [\"action\", \"confidence\", \"rationale\", \"view_spec_json\"]" +
                "}",
                "{}"
        );
    }

    @Override
    public Observation invoke(JsonNode input, AgentContext ctx) {
        log.info("智能体推理圆满结束，终局建议: action={}, confidence={}, rationaleLength={}",
                input.get("action").asText(),
                input.get("confidence").asDouble(),
                input.get("rationale").asText().length());
        return success(input);
    }
}
