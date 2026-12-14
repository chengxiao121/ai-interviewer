package com.xiao.aiagent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiao.aiagent.entity.ScoreRecord;
import com.xiao.aiagent.repository.ScoreRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AnswerEvaluatorService 后台异步评分单测（2026-12-14 异步化改造）。
 *
 * 锁定两个关键契约：
 *   1. 快照判据——首轮（上一问为 null）直接跳过，不派发 LLM 调用；
 *   2. 异步落库——非首轮时 LLM 评估 + 落库在后台完成，且用的是【调用方传入的上一问快照】
 *      而非异步线程此刻从 chatMemory 读到的内容（防写回后新题误当上一题的时序陷阱）；
 *   3. 失败降级——LLM 抛异常被异步线程吞掉，不影响调用方、不产生落库。
 */
@DisplayName("AnswerEvaluatorService 异步评分：快照判据 / 后台落库 / 失败降级")
class AnswerEvaluatorAsyncTest {

    private static final String SESSION_ID = "s1";
    private static final String CANDIDATE_ID = "c1";
    private static final String QUESTION_SNAPSHOT = "面试官：什么是线程池的核心参数？";
    private static final String EVAL_JSON = """
            {"isAnswer":true,"topic":"线程池参数","question":"什么是线程池的核心参数？",
             "score":8.0,"strengths":"答得完整","gaps":"拒绝策略不熟","nextSuggestion":"追问拒绝策略"}
            """;

    private ChatModel chatModel;
    private ChatMemory chatMemory;
    private InterviewPlanService planService;
    private ScoreRecordRepository repository;
    private AnswerEvaluatorService service;

    @BeforeEach
    void setUp() {
        chatModel = Mockito.mock(ChatModel.class);
        chatMemory = Mockito.mock(ChatMemory.class);
        planService = Mockito.mock(InterviewPlanService.class);
        repository = Mockito.mock(ScoreRecordRepository.class);
        service = new AnswerEvaluatorService(chatModel, chatMemory, planService, repository, new ObjectMapper());
    }

    @Nested
    @DisplayName("快照判据")
    class 快照判据 {

        @Test
        @DisplayName("首轮（上一问 null）→ 不派发 LLM、不落库")
        void 首轮跳过() {
            service.evaluateTurnAsync("你好", SESSION_ID, CANDIDATE_ID, null, null);

            // 同步方法直接 return（null 快照在派发前判空），不存在异步任务——无需等待即可断言
            verify(chatModel, never()).call(any(Prompt.class));
            verify(repository, never()).save(any(ScoreRecord.class));
        }

        @Test
        @DisplayName("snapshotLastAssistant 从窗口取最近一条助手消息")
        void 快照取最近助手消息() {
            when(chatMemory.get(SESSION_ID)).thenReturn(List.of(
                    new org.springframework.ai.chat.messages.UserMessage("旧回答"),
                    new AssistantMessage("面试官：上一题"),
                    new AssistantMessage("面试官：最近一题")));

            String snapshot = service.snapshotLastAssistant(SESSION_ID);

            assertEquals("面试官：最近一题", snapshot);
        }

        @Test
        @DisplayName("窗口无助手消息（空/只有用户消息）→ 快照为 null")
        void 快照为空() {
            when(chatMemory.get(SESSION_ID)).thenReturn(List.of(
                    new org.springframework.ai.chat.messages.UserMessage("只有用户消息")));

            assertNull(service.snapshotLastAssistant(SESSION_ID));
        }
    }

    @Nested
    @DisplayName("异步落库")
    class 异步落库 {

        @Test
        @DisplayName("用传入的快照评估并落库；不读 chatMemory 的当前内容")
        void 用快照评估并落库() throws Exception {
            CountDownLatch saved = new CountDownLatch(1);
            when(chatModel.call(any(Prompt.class)))
                    .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(EVAL_JSON)))));
            when(repository.findBySessionIdAndQuestion(SESSION_ID, "什么是线程池的核心参数？"))
                    .thenReturn(Optional.empty());
            when(repository.save(any(ScoreRecord.class))).thenAnswer(inv -> {
                saved.countDown();
                return inv.getArgument(0);
            });

            service.evaluateTurnAsync("corePoolSize 是核心线程数", SESSION_ID, CANDIDATE_ID, null, QUESTION_SNAPSHOT);

            assertTrue(saved.await(5, TimeUnit.SECONDS), "异步评估应在 5 秒内落库");
            // chatMemory.get 不该被异步任务读取——快照由调用方同步传入
            verify(chatMemory, never()).get(SESSION_ID);
            verify(repository).save(any(ScoreRecord.class));
        }
    }

    @Nested
    @DisplayName("失败降级")
    class 失败降级 {

        @Test
        @DisplayName("LLM 抛异常 → 异步线程吞掉、不落库、调用方不受影响")
        void 异常被吞() throws Exception {
            CountDownLatch latch = new CountDownLatch(1);
            when(chatModel.call(any(Prompt.class))).thenAnswer(inv -> {
                latch.countDown();
                throw new IllegalStateException("模拟 LLM 故障");
            });

            service.evaluateTurnAsync("回答", SESSION_ID, CANDIDATE_ID, null, QUESTION_SNAPSHOT);

            assertTrue(latch.await(5, TimeUnit.SECONDS));
            Thread.sleep(100);
            verify(repository, never()).save(any(ScoreRecord.class));
        }
    }
}
