package com.crypto.cognition.feedback;

import com.crypto.cognition.model.ModelRegistryPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static com.crypto.cognition.testsupport.MockitoGenericSupport.anyResultSetExtractor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * ModelRetrainService 单元测试类
 *
 * @author Qingyang Han
 * @since 3.7.0
 */
public class ModelRetrainServiceTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Mock
    private ModelRegistryPort modelRegistryPort;

    private ModelRetrainService modelRetrainService;

    @BeforeEach
    public void setUp() {
        MockitoAnnotations.openMocks(this);
        modelRetrainService = new ModelRetrainService(clickHouseJdbcTemplate, modelRegistryPort);
    }

    @Test
    public void evaluateAndTriggerRetrain_反馈拒绝率低于阈值_不触发模型重训() {
        // Arrange
        String modelName = "signal_model";
        // 模拟 ClickHouse 查询结果: 总反馈 10 个，9 个接受 (ACCEPT)，1 个拒绝 (REJECT)，拒绝率 10%
        when(clickHouseJdbcTemplate.query(any(String.class), anyResultSetExtractor()))
                .thenAnswer(invocation -> {
                    org.springframework.jdbc.core.ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
                    when(rs.next()).thenReturn(true);
                    when(rs.getInt("total_count")).thenReturn(10);
                    when(rs.getInt("accept_count")).thenReturn(9);
                    when(rs.getInt("reject_count")).thenReturn(1);
                    return extractor.extractData(rs);
                });

        // Act
        Optional<String> result = modelRetrainService.evaluateAndTriggerRetrain(modelName);

        // Assert
        assertFalse(result.isPresent());
        verifyNoInteractions(modelRegistryPort);
    }

    @Test
    public void evaluateAndTriggerRetrain_反馈拒绝率高于阈值_触发模拟重训并注册影子模型() {
        // Arrange
        String modelName = "signal_model";
        // 模拟 ClickHouse 查询结果: 总反馈 10 个，6 个接受 (ACCEPT)，4 个拒绝 (REJECT)，拒绝率 40%
        when(clickHouseJdbcTemplate.query(any(String.class), anyResultSetExtractor()))
                .thenAnswer(invocation -> {
                    org.springframework.jdbc.core.ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
                    when(rs.next()).thenReturn(true);
                    when(rs.getInt("total_count")).thenReturn(10);
                    when(rs.getInt("accept_count")).thenReturn(6);
                    when(rs.getInt("reject_count")).thenReturn(4);
                    return extractor.extractData(rs);
                });

        // Act
        Optional<String> result = modelRetrainService.evaluateAndTriggerRetrain(modelName);

        // Assert
        assertTrue(result.isPresent());
        String newVersion = result.get();
        assertTrue(newVersion.startsWith("v_"));

        // Verify registration
        verify(modelRegistryPort, times(1)).registerShadowModel(
                eq(modelName), eq(newVersion), eq("models/" + modelName + "_" + newVersion + ".onnx")
        );
    }
}
