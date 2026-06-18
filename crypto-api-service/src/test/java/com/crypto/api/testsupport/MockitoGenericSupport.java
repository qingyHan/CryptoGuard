package com.crypto.api.testsupport;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;

/**
 * Typed Mockito helpers for generic captors and matchers used by API tests.
 */
public final class MockitoGenericSupport {

    private MockitoGenericSupport() {
    }

    public static <T> ArgumentCaptor<List<T>> listCaptor() {
        return ArgumentCaptor.captor();
    }

    public static <K, V> ArgumentCaptor<Map<K, V>> mapCaptor() {
        return ArgumentCaptor.captor();
    }

    public static <T> ArgumentCaptor<LambdaUpdateWrapper<T>> lambdaUpdateWrapperCaptor() {
        return ArgumentCaptor.captor();
    }

    public static <T> ArgumentCaptor<UpdateWrapper<T>> updateWrapperCaptor() {
        return ArgumentCaptor.captor();
    }

    public static <T> ArgumentCaptor<QueryWrapper<T>> queryWrapperCaptor() {
        return ArgumentCaptor.captor();
    }

    public static <T> ArgumentCaptor<Page<T>> pageCaptor() {
        return ArgumentCaptor.captor();
    }

    public static <T> Wrapper<T> anyQueryWrapper() {
        return any();
    }

    public static <T> Wrapper<T> anyUpdateWrapper() {
        return any();
    }

    public static <T> Page<T> anyPage() {
        return any();
    }

    public static <T> ResultSetExtractor<T> anyResultSetExtractor() {
        return any();
    }
}
