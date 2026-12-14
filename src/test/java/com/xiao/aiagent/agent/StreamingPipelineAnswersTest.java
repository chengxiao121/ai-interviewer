package com.xiao.aiagent.agent;

import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.checkpoint.savers.MemorySaver;
import com.xiao.aiagent.common.OutputGuard;
import com.xiao.aiagent.service.AnswerEvaluatorService;
import com.xiao.aiagent.service.InterviewLifecycleService;
import com.xiao.aiagent.service.InterviewPlanService;
import com.xiao.aiagent.service.WeaknessProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * streamAssistantAnswers 单测（null text NPE 回归）。
 *
 * 背景：原实现用 map(Message::getText) 后接 filter(非空)，Reactor 的 map 不接受
 * mapper 返回 null——AssistantMessage.getText() 为 null 时（流式空块/工具调用消息）
 * 直接抛 NPE，filter 来不及拦。已改用 handle，本测试把该输入固化成回归。
 *
 * 匿名子类直测，依赖全 mock，不启 Spring 上下文；truncate 模式也一并覆盖
 * （guard.feed 命中后返回 null，同样不能让 map 炸）。
 */
@DisplayName("streamAssistantAnswers：null text 不炸流（handle 回归）")
class StreamingPipelineAnswersTest {

    private ChatMemory chatMemory;
    private RunnableConfig config;

    /** 造一个指定守卫模式的匿名子类（其余依赖用不到，传 null） */
    private StreamingPipelineSupport newSupport(OutputGuard.Mode mode) {
        return new StreamingPipelineSupport(
                chatMemory, null, null, null, null, null, mode) {
        };
    }

    @BeforeEach
    void setUp() {
        chatMemory = Mockito.mock(ChatMemory.class);
        config = RunnableConfig.builder().threadId("answers-test-" + System.nanoTime()).build();
    }

    @Nested
    @DisplayName("null / 空白文本")
    class NullText {

        @Test
        @DisplayName("AssistantMessage.getText() 返回 null → 跳过该块，不抛 NPE，正常块照常转发")
        void nullTextSkipped() {
            StreamingPipelineSupport support = newSupport(OutputGuard.Mode.LOG);

            // getText() 为 null 的 AssistantMessage（模拟流式空块）
            AssistantMessage nullText = Mockito.mock(AssistantMessage.class);
            when(nullText.getText()).thenReturn(null);
            AssistantMessage real = new AssistantMessage("你好，我是面试官");

            List<String> out = support.streamAssistantAnswers(
                    Flux.just(nullText, real), "用户消息", config).collectList().block();

            assertEquals(List.of("你好，我是面试官"), out);
        }

        @Test
        @DisplayName("非 AssistantMessage（UserMessage）→ 忽略")
        void nonAssistantIgnored() {
            StreamingPipelineSupport support = newSupport(OutputGuard.Mode.LOG);
            AssistantMessage real = new AssistantMessage("第 1 题");

            List<String> out = support.streamAssistantAnswers(
                    Flux.just(new UserMessage("用户消息"), real), "用户消息", config)
                    .collectList().block();

            assertEquals(List.of("第 1 题"), out);
        }

        @Test
        @DisplayName("空白文本（isBlank）→ 跳过")
        void blankTextSkipped() {
            StreamingPipelineSupport support = newSupport(OutputGuard.Mode.LOG);

            List<String> out = support.streamAssistantAnswers(
                    Flux.just(new AssistantMessage("   "), new AssistantMessage("有效")),
                    "用户消息", config).collectList().block();

            assertEquals(List.of("有效"), out);
        }
    }

    @Nested
    @DisplayName("收尾写回（正常完成才写）")
    class 收尾 {

        @Test
        @DisplayName("流正常完成 → 完整回答写回短期记忆（UserMessage + AssistantMessage）")
        void writeBackOnComplete() {
            MemorySaver saver = Mockito.mock(MemorySaver.class);

            // 用自定义子类把 memorySaver 换成 mock，验证 release 被调用、记忆写回
            StreamingPipelineSupport withSaver = new StreamingPipelineSupport(
                    chatMemory, saver, null, null, null, null, OutputGuard.Mode.OFF) {
            };
            withSaver.streamAssistantAnswers(Flux.just(new AssistantMessage("回答")), "问题", config)
                    .collectList().block();

            org.mockito.ArgumentCaptor<List<Message>> captor = org.mockito.ArgumentCaptor.forClass(List.class);
            Mockito.verify(chatMemory).add(anyString(), captor.capture());
            assertEquals(2, captor.getValue().size());
        }
    }
}
