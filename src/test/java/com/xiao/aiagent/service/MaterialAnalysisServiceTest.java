package com.xiao.aiagent.service;

import com.xiao.aiagent.agent.JdAnalyzerAgent;
import com.xiao.aiagent.agent.MaterialInterviewPipeline;
import com.xiao.aiagent.agent.ResumeAnalyzerAgent;
import com.xiao.aiagent.repository.MaterialProfileRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MaterialAnalysisService 上传即分析单测。
 * 锁定四条契约：
 *   1. 幂等——已有画像的资料跳过分析，不重复烧 LLM；
 *   2. 按类型分发——简历跑简历分析官、JD 跑 JD 分析官，sessionId/metadata 都传 materialId；
 *   3. 失败降级——读资料失败吞掉，不影响上传调用方；
 *   4. 空 id 直接返回。
 */
@DisplayName("MaterialAnalysisService：上传即分析")
class MaterialAnalysisServiceTest {

    private JdAnalyzerAgent jdAnalyzer;
    private ResumeAnalyzerAgent resumeAnalyzer;
    private MaterialStoreService storeService;
    private MaterialProfileRepository repo;
    private MaterialAnalysisService service;

    @BeforeEach
    void setUp() {
        jdAnalyzer = Mockito.mock(JdAnalyzerAgent.class);
        resumeAnalyzer = Mockito.mock(ResumeAnalyzerAgent.class);
        storeService = Mockito.mock(MaterialStoreService.class);
        repo = Mockito.mock(MaterialProfileRepository.class);
        service = new MaterialAnalysisService(jdAnalyzer, resumeAnalyzer, storeService, repo);
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    /** 让简历分析在被调用时 countDown，测试据此等待异步任务完成 */
    private CountDownLatch stubResumeDone() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        when(storeService.loadAsTexts(List.of("RESUME-1"))).thenAnswer(inv -> {
            latch.countDown();
            return Map.of(MaterialInterviewPipeline.Material.RESUME, "简历文本");
        });
        return latch;
    }

    @Nested
    @DisplayName("派发判据")
    class 派发判据 {
        @Test
        @DisplayName("简历未分析 → 简历分析官跑一次，materialId 同时作 threadId 与归属键")
        void 简历派发() throws Exception {
            CountDownLatch done = stubResumeDone();
            when(repo.existsByMaterialId("RESUME-1")).thenReturn(false);

            service.analyzeAsync("RESUME-1");

            assertTrue(done.await(5, TimeUnit.SECONDS), "异步分析应在 5 秒内派发");
            Thread.sleep(100);
            verify(resumeAnalyzer).analyze(anyString(), eq("RESUME-1"), eq("RESUME-1"));
            verify(jdAnalyzer, never()).analyze(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("已有画像 → 跳过，不读资料不跑分析官")
        void 幂等跳过() throws Exception {
            when(repo.existsByMaterialId("RESUME-1")).thenReturn(true);

            service.analyzeAsync("RESUME-1");
            Thread.sleep(150);

            verify(storeService, never()).loadAsTexts(anyList());
            verify(resumeAnalyzer, never()).analyze(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("空 id → 直接返回")
        void 空id() throws Exception {
            service.analyzeAsync(null);
            service.analyzeAsync("");
            Thread.sleep(100);
            verify(repo, never()).existsByMaterialId(anyString());
        }
    }

    @Nested
    @DisplayName("失败降级")
    class 失败降级 {
        @Test
        @DisplayName("读资料抛异常 → 异步吞掉，不跑分析官")
        void 读失败吞掉() throws Exception {
            when(repo.existsByMaterialId("RESUME-1")).thenReturn(false);
            when(storeService.loadAsTexts(List.of("RESUME-1")))
                    .thenThrow(new IllegalArgumentException("资料不存在"));

            service.analyzeAsync("RESUME-1");
            Thread.sleep(150);

            verify(resumeAnalyzer, never()).analyze(anyString(), anyString(), anyString());
        }
    }
}
