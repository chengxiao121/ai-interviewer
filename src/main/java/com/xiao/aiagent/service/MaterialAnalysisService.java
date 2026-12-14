package com.xiao.aiagent.service;

import com.xiao.aiagent.agent.JdAnalyzerAgent;
import com.xiao.aiagent.agent.MaterialInterviewPipeline;
import com.xiao.aiagent.agent.ResumeAnalyzerAgent;
import com.xiao.aiagent.repository.MaterialProfileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 上传即分析（2026-12-14）：资料上传成功即后台异步跑对应分析官，画像按资料 id 落库。
 *
 * 与旧预热（InterviewWarmupService，已删除）的区别：
 *   旧：入场后按 sessionId 预热 → 画像绑会话，换会话要重跑；
 *   新：上传时按 materialId 分析 → 画像绑资料，跨会话复用；begin 入场时投影到会话。
 *
 * 时序：用户传简历/JD → upload 返回 → 本服务异步派发分析官 →
 *       saveMaterialProfile 工具把画像落库（material_id 列）→ 用户填名字点开始 →
 *       begin 入场按 materialId 取画像投影到会话 → 面试官直接出题（不等分析）。
 *
 * 幂等：按 materialId 查到已有画像则跳过（同一份资料只分析一次，与上传去重同一判据）。
 * 失败降级：分析是"提速增强"，任何失败只记日志——begin 入场投影为空时回退到
 *   旧的流水线现场分析（MaterialInterviewPipeline 按 sessionId 无画像时照常跑分析官）。
 */
@Service
public class MaterialAnalysisService {

    private static final Logger log = LoggerFactory.getLogger(MaterialAnalysisService.class);

    private final JdAnalyzerAgent jdAnalyzer;
    private final ResumeAnalyzerAgent resumeAnalyzer;
    private final MaterialStoreService materialStoreService;
    private final MaterialProfileRepository profileRepository;

    /** 后台分析执行器（固定 2 线程守护线程）：不阻塞上传接口 */
    private final ExecutorService analysisExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "material-analysis");
        t.setDaemon(true);
        return t;
    });

    public MaterialAnalysisService(JdAnalyzerAgent jdAnalyzer,
                                   ResumeAnalyzerAgent resumeAnalyzer,
                                   MaterialStoreService materialStoreService,
                                   MaterialProfileRepository profileRepository) {
        this.jdAnalyzer = jdAnalyzer;
        this.resumeAnalyzer = resumeAnalyzer;
        this.materialStoreService = materialStoreService;
        this.profileRepository = profileRepository;
    }

    /**
     * 派发分析任务（立即返回）。重复派发安全：已有画像跳过，不重复烧 LLM。
     *
     * @param materialId 上传返回的资料 id（JD-xxx / RESUME-xxx）
     */
    public void analyzeAsync(String materialId) {
        CompletableFuture.runAsync(() -> {
            try {
                doAnalyze(materialId);
            } catch (Exception e) {
                log.warn("上传即分析失败（不影响上传，面试会回退到现场分析）：materialId={}, {}",
                        materialId, e.getMessage());
            }
        }, analysisExecutor);
    }

    private void doAnalyze(String materialId) {
        if (materialId == null || materialId.isBlank()) return;
        if (profileRepository.existsByMaterialId(materialId)) {
            log.info("上传即分析跳过：资料已有画像 materialId={}", materialId);
            return;
        }

        Map<MaterialInterviewPipeline.Material, String> texts;
        try {
            texts = materialStoreService.loadAsTexts(List.of(materialId));
        } catch (Exception e) {
            log.warn("上传即分析读资料失败：materialId={}, {}", materialId, e.getMessage());
            return;
        }

        // threadId 用 materialId：分析官工具落库的会话列也填 materialId（面试官不按此列取数，
        // 真正按 material_id 列投影到会话）。metadata 写入 materialId 才是归属关键。
        if (texts.containsKey(MaterialInterviewPipeline.Material.RESUME)) {
            String msg = "【资料·RESUME】\n" + texts.get(MaterialInterviewPipeline.Material.RESUME);
            resumeAnalyzer.analyze(msg, materialId, materialId);
            log.info("上传即分析完成：简历 materialId={}", materialId);
        }
        if (texts.containsKey(MaterialInterviewPipeline.Material.JD)) {
            String msg = "【资料·JD】\n" + texts.get(MaterialInterviewPipeline.Material.JD);
            jdAnalyzer.analyze(msg, materialId, materialId);
            log.info("上传即分析完成：JD materialId={}", materialId);
        }
    }

    /** 释放分析线程（应用关闭时由 Spring 调用） */
    @jakarta.annotation.PreDestroy
    public void shutdown() {
        analysisExecutor.shutdownNow();
    }
}
