package com.crypto.api.cognition.outbound;

import com.crypto.api.service.CognitionStreamAdmissionGuard.Permit;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.CallableProcessingInterceptor;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

/** 在 MVC 调度与流复制之间一次性交接上游响应及准入名额。 */
@Slf4j
public final class CognitionStreamResponse implements StreamingResponseBody, CallableProcessingInterceptor {
    private static final String REQUEST_ATTRIBUTE = CognitionStreamResponse.class.getName();

    private final CognitionPyClient client;
    private final InputStream upstream;
    private final HttpServletResponse response;
    private final Permit permit;
    private final AtomicBoolean pending = new AtomicBoolean(true);

    private CognitionStreamResponse(CognitionPyClient client, InputStream upstream,
                                    HttpServletResponse response, Permit permit) {
        this.client = client;
        this.upstream = upstream;
        this.response = response;
        this.permit = permit;
    }

    public static CognitionStreamResponse attach(HttpServletRequest request, HttpServletResponse response,
                                                 CognitionPyClient client, InputStream upstream, Permit permit) {
        var stream = new CognitionStreamResponse(client, upstream, response, permit);
        try {
            request.setAttribute(REQUEST_ATTRIBUTE, stream);
            WebAsyncUtils.getAsyncManager(request).registerCallableInterceptor(REQUEST_ATTRIBUTE, stream);
            return stream;
        } catch (RuntimeException failure) {
            stream.closeIfPending();
            throw failure;
        }
    }

    @Override
    public void writeTo(@NonNull OutputStream output) throws IOException {
        if (!pending.compareAndSet(true, false)) {
            throw new AsyncRequestNotUsableException("Cognition stream request already completed");
        }
        try (permit) {
            // Spring MVC 可能忽略输出流的 flush，SSE 需要显式刷新 Servlet 响应。
            client.transferStream(upstream, output, response::flushBuffer);
        }
    }

    @Override
    public <T> Object handleTimeout(NativeWebRequest request, Callable<T> task) {
        closeIfPending();
        return RESULT_NONE;
    }

    @Override
    public <T> Object handleError(NativeWebRequest request, Callable<T> task, Throwable failure) {
        closeIfPending();
        return RESULT_NONE;
    }

    @Override
    public <T> void afterCompletion(NativeWebRequest request, Callable<T> task) {
        closeIfPending();
    }

    private void closeIfPending() {
        if (pending.compareAndSet(true, false)) {
            try (permit) {
                upstream.close();
            } catch (IOException failure) {
                log.warn("未进入传输的认知流关闭失败: type={}", failure.getClass().getSimpleName());
            }
        }
    }

    /** MVC 未能启动异步处理时，由初次同步请求的完成回调接管。 */
    public static final class CleanupInterceptor implements HandlerInterceptor {
        @Override
        public void afterCompletion(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                    @NonNull Object handler, Exception failure) {
            if (request.getAttribute(REQUEST_ATTRIBUTE) instanceof CognitionStreamResponse stream) {
                stream.closeIfPending();
            }
        }
    }
}
