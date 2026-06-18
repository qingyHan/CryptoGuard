package com.crypto.cognition.testsupport;

import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;

import javax.net.ssl.SSLSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;

/**
 * Typed Mockito helpers for generic captors, matchers, and HTTP response test doubles.
 */
public final class MockitoGenericSupport {

    private MockitoGenericSupport() {
    }

    public static <T> RowMapper<T> anyRowMapper() {
        return any();
    }

    public static <T> ResultSetExtractor<T> anyResultSetExtractor() {
        return any();
    }

    public static <T> ArgumentCaptor<RowMapper<T>> rowMapperCaptor() {
        return ArgumentCaptor.captor();
    }

    public static <T> HttpResponse<T> httpResponse(int statusCode, T body) {
        return new StubHttpResponse<>(statusCode, body);
    }

    public static <T> HttpResponse.BodyHandler<T> anyBodyHandler() {
        return any();
    }

    private record StubHttpResponse<T>(int statusCode, T body) implements HttpResponse<T> {

        @Override
        public HttpRequest request() {
            return null;
        }

        @Override
        public Optional<HttpResponse<T>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public HttpHeaders headers() {
            return HttpHeaders.of(Map.of(), (name, value) -> true);
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            return URI.create("http://localhost");
        }

        @Override
        public HttpClient.Version version() {
            return HttpClient.Version.HTTP_1_1;
        }
    }
}
