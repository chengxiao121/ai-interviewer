package com.xiao.aiagent.service;

import com.xiao.aiagent.entity.MaterialProfile;
import com.xiao.aiagent.repository.MaterialProfileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 画像投影（上传即分析配套）：把按资料 id 落库的画像复制到当前会话名下，
 * 让原有"按 sessionId 取数"的下游（面试官 loadCodeFacts / 计划生成 / 流水线复用判断）
 * 零改动就能读到——避免大改核心链路。
 *
 * 时序：上传即分析按 materialId 落画像 → begin 入场时调本服务投影 →
 *       画像同时存在于 materialId 归属（原件）与 sessionId 归属（副本）。
 *
 * 幂等：目标会话已有同类型画像则跳过该类型，不重复插副本。
 * 未就绪：某资料还没分析完（异步）→ 该资料无画像可投影，跳过；
 *         begin 出首题走 chatWithMaterials，流水线按 sessionId 查不到会现场分析兜底。
 */
@Service
public class MaterialProfileProjectionService {

    private static final Logger log = LoggerFactory.getLogger(MaterialProfileProjectionService.class);

    private final MaterialProfileRepository profileRepository;

    public MaterialProfileProjectionService(MaterialProfileRepository profileRepository) {
        this.profileRepository = profileRepository;
    }

    /**
     * 把资料画像投影到会话。
     *
     * @param materialIds 本场绑定的资料 id 列表
     * @param sessionId   目标会话 id
     * @return 本次投影的副本数量（0 = 无画像可投影或已全部投影过）
     */
    public int projectToSession(List<String> materialIds, String sessionId) {
        if (materialIds == null || materialIds.isEmpty()) return 0;
        int projected = 0;
        for (String materialId : materialIds) {
            List<MaterialProfile> originals = profileRepository.findByMaterialIdOrderByCreatedAtAsc(materialId);
            for (MaterialProfile origin : originals) {
                // 幂等：该会话已有同类型画像（原投影或现场分析的）→ 跳过
                if (profileRepository.existsBySessionIdAndProfileType(sessionId, origin.getProfileType())) {
                    continue;
                }
                profileRepository.save(new MaterialProfile(
                        sessionId, materialId, origin.getFilePath(), origin.getProfileType(),
                        origin.getFactsJson(), LocalDateTime.now()));
                projected++;
            }
        }
        if (projected > 0) {
            log.info("画像投影完成：sessionId={}, 本次投影 {} 条", sessionId, projected);
        }
        return projected;
    }
}
