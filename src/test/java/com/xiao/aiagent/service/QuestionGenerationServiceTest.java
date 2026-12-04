package com.xiao.aiagent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * QuestionGenerationService 纯函数单测（RAG 回归）。
 * LLM 链路本身不测（需真实模型，链路外围的 JSON 提取/归一/拼接才测）。
 */
@DisplayName("QuestionGenerationService：生成结果的确定性处理")
class QuestionGenerationServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Nested
    @DisplayName("parseGenerated：LLM 输出 → 题目列表")
    class 解析生成结果 {

        @Test
        @DisplayName("纯 JSON 数组：正确解析全部字段")
        void 纯数组() throws Exception {
            String json = """
                    [{"stem":"什么是线程池？","referenceAnswer":"复用线程","category":"并发",
                      "difficulty":"HARD","keyPoints":"corePoolSize","scoringCriteria":"答出复用",
                      "followUps":["参数有哪些？"]}]
                    """;
            var list = QuestionGenerationService.parseGenerated(json, objectMapper);
            assertEquals(1, list.size());
            assertEquals("什么是线程池？", list.get(0).stem());
            assertEquals("HARD", list.get(0).difficulty());
            assertEquals(List.of("参数有哪些？"), list.get(0).followUps());
        }

        @Test
        @DisplayName("带 ```json 围栏和前后解释：LlmJson 提取后仍能解析")
        void 带围栏() throws Exception {
            String text = "好的，生成如下：\n```json\n[{\"stem\":\"题\",\"referenceAnswer\":\"答\"}]\n```\n希望有帮助";
            var list = QuestionGenerationService.parseGenerated(text, objectMapper);
            assertEquals(1, list.size());
            assertEquals("题", list.get(0).stem());
        }
    }

    @Nested
    @DisplayName("normalizeDifficulty：难度归一")
    class 难度归一 {

        @Test
        @DisplayName("标准值大小写不敏感：easy/EASY → EASY")
        void 大小写() {
            assertEquals("EASY", QuestionGenerationService.normalizeDifficulty("easy"));
            assertEquals("HARD", QuestionGenerationService.normalizeDifficulty(" HARD "));
        }

        @Test
        @DisplayName("未知值/null → MEDIUM（不把脏值落库）")
        void 兜底() {
            assertEquals("MEDIUM", QuestionGenerationService.normalizeDifficulty("困难"));
            assertEquals("MEDIUM", QuestionGenerationService.normalizeDifficulty(null));
        }
    }

    @Nested
    @DisplayName("joinFollowUps：追问池拼接")
    class 追问拼接 {

        @Test
        @DisplayName("多行追问用换行拼接，空项被过滤")
        void 正常拼接() {
            assertEquals("问一\n问二", QuestionGenerationService.joinFollowUps(List.of("问一", "  ", "问二")));
        }

        @Test
        @DisplayName("空列表/null → null（落库不写空串）")
        void 空值() {
            assertEquals(null, QuestionGenerationService.joinFollowUps(List.of()));
            assertEquals(null, QuestionGenerationService.joinFollowUps(null));
        }
    }
}
