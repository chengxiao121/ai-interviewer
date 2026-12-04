package com.xiao.aiagent.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RagChatService 纯函数单测：知识片段拼装的反幻觉护栏。 */
@DisplayName("RagChatService：知识片段拼装")
class RagChatServiceTest {

    @Nested
    @DisplayName("buildContext")
    class 上下文拼装 {

        @Test
        @DisplayName("有命中：按序号编号拼装全部片段")
        void 有命中() {
            String context = RagChatService.buildContext(List.of("片段一", "片段二"));
            assertTrue(context.contains("[1] 片段一"));
            assertTrue(context.contains("[2] 片段二"));
        }

        @Test
        @DisplayName("无命中：明确提示未检索到，不让模型裸答")
        void 无命中() {
            String context = RagChatService.buildContext(List.of());
            assertTrue(context.contains("未检索到"));
            assertEquals("（知识库中未检索到相关片段）", context);
        }

        @Test
        @DisplayName("null 列表：与空列表同样处理")
        void null列表() {
            assertEquals("（知识库中未检索到相关片段）", RagChatService.buildContext(null));
        }
    }
}
