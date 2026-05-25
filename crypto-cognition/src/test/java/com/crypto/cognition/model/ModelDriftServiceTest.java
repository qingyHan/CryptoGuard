package com.crypto.cognition.model;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * ModelDriftService 单元测试类
 *
 * @author Qingyang Han
 * @since 3.5.0
 */
public class ModelDriftServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ModelRegistryPort modelRegistryPort;

    private ModelDriftService modelDriftService;

    @BeforeEach
    public void setUp() {
        MockitoAnnotations.openMocks(this);
        modelDriftService = new ModelDriftService(redisTemplate, modelRegistryPort);
    }

    @Test
    public void checkDriftAndSwitch_未发生模型漂移_不进行重载切换() {
        // Arrange
        double currentMae = 0.15; // 低于阈值 0.25
        String activeVersion = "v_1.0.0";
        String candidateVersion = "v_1.1.0_shadow";
        String candidatePath = "models/signal_model_v110.onnx";

        // Act
        boolean result = modelDriftService.checkDriftAndSwitch(currentMae, activeVersion, candidateVersion, candidatePath);

        // Assert
        assertFalse(result);
        verifyNoInteractions(redisTemplate);
        verifyNoInteractions(modelRegistryPort);
    }

    @Test
    public void checkDriftAndSwitch_触发模型漂移_进行影子部署与Redis热重载广播() {
        // Arrange
        double currentMae = 0.32; // 高于阈值 0.25
        String activeVersion = "v_1.0.0";
        String candidateVersion = "v_1.1.0_shadow";
        String candidatePath = "models/signal_model_v110.onnx";

        // Act
        boolean result = modelDriftService.checkDriftAndSwitch(currentMae, activeVersion, candidateVersion, candidatePath);

        // Assert
        assertTrue(result);

        // Verify status updates
        verify(modelRegistryPort, times(1)).updateModelStatus(candidateVersion, "SHADOW");
        verify(modelRegistryPort, times(1)).updateModelStatus(activeVersion, "RETIRED");
        verify(modelRegistryPort, times(1)).updateModelStatus(candidateVersion, "ACTIVE");

        // Verify Redis message broadcast
        verify(redisTemplate, times(1)).convertAndSend("model:reload", candidatePath);
    }
}
