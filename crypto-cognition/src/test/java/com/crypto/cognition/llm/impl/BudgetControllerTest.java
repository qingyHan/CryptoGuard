package com.crypto.cognition.llm.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * BudgetController 单元测试。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("BudgetController — Token 预算控制器")
class BudgetControllerTest {

    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOps;

    private BudgetController budgetController;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        budgetController = new BudgetController(redisTemplate);
        budgetController.configure(5_000_000L, 150_000_000L, 80);
    }

    @Test
    @DisplayName("recordUsage — 正常记录 Token 使用量")
    void testRecordUsage() {
        when(valueOps.increment(anyString(), eq(700L))).thenReturn(700L);

        budgetController.recordUsage(700);

        verify(valueOps, times(2)).increment(anyString(), eq(700L));
    }

    @Test
    @DisplayName("recordUsage — 忽略零和负值")
    void testRecordUsageIgnoresZero() {
        budgetController.recordUsage(0);
        budgetController.recordUsage(-100);

        verify(valueOps, never()).increment(anyString(), anyLong());
    }

    @Test
    @DisplayName("isOverBudget — 日级超限返回 true")
    void testDailyOverBudget() {
        when(valueOps.get(startsWith("cognition:budget:daily:"))).thenReturn("5000001");
        when(valueOps.get(startsWith("cognition:budget:monthly:"))).thenReturn("0");

        assertTrue(budgetController.isOverBudget());
    }

    @Test
    @DisplayName("isOverBudget — 未超限返回 false")
    void testNotOverBudget() {
        when(valueOps.get(startsWith("cognition:budget:daily:"))).thenReturn("1000");
        when(valueOps.get(startsWith("cognition:budget:monthly:"))).thenReturn("50000");

        assertFalse(budgetController.isOverBudget());
    }

    @Test
    @DisplayName("getBudgetStatus — 格式化输出")
    void testBudgetStatus() {
        when(valueOps.get(startsWith("cognition:budget:daily:"))).thenReturn("2500000");
        when(valueOps.get(startsWith("cognition:budget:monthly:"))).thenReturn("75000000");

        String status = budgetController.getBudgetStatus();

        assertTrue(status.contains("50.0%")); // daily 50%
        assertTrue(status.contains("日级"));
        assertTrue(status.contains("月级"));
    }
}
