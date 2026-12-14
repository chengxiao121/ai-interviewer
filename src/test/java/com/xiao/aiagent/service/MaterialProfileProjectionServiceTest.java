package com.xiao.aiagent.service;

import com.xiao.aiagent.entity.MaterialProfile;
import com.xiao.aiagent.repository.MaterialProfileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MaterialProfileProjectionService 画像投影单测。
 * 锁定三条契约：
 *   1. 按资料 id 取原件，复制到目标会话（material_id 保留，供再次投影溯源）；
 *   2. 幂等——目标会话已有同类型画像则跳过，不重复插；
 *   3. 多资料/多类型逐条处理，空资料列表直接返回 0。
 */
@DisplayName("MaterialProfileProjectionService：画像投影")
class MaterialProfileProjectionServiceTest {

    private MaterialProfileRepository repo;
    private MaterialProfileProjectionService service;

    @BeforeEach
    void setUp() {
        repo = Mockito.mock(MaterialProfileRepository.class);
        service = new MaterialProfileProjectionService(repo);
    }

    private static MaterialProfile profile(String materialId, String type) {
        return new MaterialProfile(materialId, materialId, "简历.pdf", type, "{\"k\":\"v\"}", LocalDateTime.now());
    }

    @Nested
    @DisplayName("投影主路径")
    class 投影主路径 {
        @Test
        @DisplayName("简历画像 → 复制到会话，material_id 保留")
        void 单条投影() {
            when(repo.findByMaterialIdOrderByCreatedAtAsc("RESUME-1"))
                    .thenReturn(List.of(profile("RESUME-1", "RESUME")));
            when(repo.existsBySessionIdAndProfileType("s1", "RESUME")).thenReturn(false);

            assertEquals(1, service.projectToSession(List.of("RESUME-1"), "s1"));

            ArgumentCaptor<MaterialProfile> captor = ArgumentCaptor.forClass(MaterialProfile.class);
            verify(repo).save(captor.capture());
            assertEquals("s1", captor.getValue().getSessionId());
            assertEquals("RESUME-1", captor.getValue().getMaterialId());
            assertEquals("RESUME", captor.getValue().getProfileType());
        }

        @Test
        @DisplayName("简历+JD 两份资料 → 各投影一条")
        void 多份资料() {
            when(repo.findByMaterialIdOrderByCreatedAtAsc("RESUME-1"))
                    .thenReturn(List.of(profile("RESUME-1", "RESUME")));
            when(repo.findByMaterialIdOrderByCreatedAtAsc("JD-1"))
                    .thenReturn(List.of(profile("JD-1", "JD")));
            when(repo.existsBySessionIdAndProfileType(any(), any())).thenReturn(false);

            assertEquals(2, service.projectToSession(List.of("RESUME-1", "JD-1"), "s1"));
            verify(repo, times(2)).save(any());
        }
    }

    @Nested
    @DisplayName("边界与幂等")
    class 边界与幂等 {
        @Test
        @DisplayName("空资料列表 → 返回 0，不查库不落库")
        void 空列表() {
            assertEquals(0, service.projectToSession(List.of(), "s1"));
            assertEquals(0, service.projectToSession(null, "s1"));
            verify(repo, never()).findByMaterialIdOrderByCreatedAtAsc(any());
            verify(repo, never()).save(any());
        }

        @Test
        @DisplayName("目标会话已有同类型画像 → 跳过（幂等，不重复插）")
        void 幂等跳过() {
            when(repo.findByMaterialIdOrderByCreatedAtAsc("RESUME-1"))
                    .thenReturn(List.of(profile("RESUME-1", "RESUME")));
            when(repo.existsBySessionIdAndProfileType("s1", "RESUME")).thenReturn(true);

            assertEquals(0, service.projectToSession(List.of("RESUME-1"), "s1"));
            verify(repo, never()).save(any());
        }

        @Test
        @DisplayName("资料还没有画像（分析未完成）→ 跳过，不报错")
        void 画像未就绪() {
            when(repo.findByMaterialIdOrderByCreatedAtAsc("RESUME-1")).thenReturn(List.of());

            assertEquals(0, service.projectToSession(List.of("RESUME-1"), "s1"));
            verify(repo, never()).save(any());
        }
    }
}
