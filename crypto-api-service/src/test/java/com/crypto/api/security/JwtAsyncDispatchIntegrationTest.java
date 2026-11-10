package com.crypto.api.security;

import com.crypto.api.entity.User;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.repository.RoleMapper;

import com.crypto.api.config.SecurityConfig;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.MalformedJwtException;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/** 使用真实安全过滤链验证流式请求完成派发，不连接数据库或外部模型。 */
@SpringJUnitWebConfig(JwtAsyncDispatchIntegrationTest.TestConfig.class)
class JwtAsyncDispatchIntegrationTest {

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private JwtTokenProvider tokenProvider;
    @Autowired
    private JwtRevocationService revocationService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        reset(tokenProvider, revocationService);
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void streamingCompletionRestoresAuthenticationWithoutCreatingSession() throws Exception {
        Claims claims = mock(Claims.class);
        when(tokenProvider.parseClaims("access-token")).thenReturn(claims);
        when(claims.get(JwtTokenProvider.CLAIM_TOKEN_TYPE, String.class))
                .thenReturn(JwtTokenProvider.TOKEN_TYPE_ACCESS);
        when(claims.getId()).thenReturn("stream-jti");
        when(claims.getSubject()).thenReturn("alice");
        when(claims.get(JwtTokenProvider.CLAIM_USER_ID)).thenReturn(42L);
        when(claims.getExpiration()).thenReturn(new java.util.Date());

        MvcResult initial = mvc.perform(post("/api/cognition/test-stream")
                        .header("Authorization", "Bearer access-token"))
                .andExpect(request().asyncStarted()).andReturn();
        initial.getAsyncResult(5_000);
        assertNull(SecurityContextHolder.getContext().getAuthentication());

        MvcResult completed = mvc.perform(asyncDispatch(initial))
                .andExpect(status().isOk())
                .andExpect(content().string("event: done\ndata: alice\n\n"))
                .andReturn();

        assertNull(completed.getRequest().getSession(false));
        verify(tokenProvider, times(1)).parseClaims("access-token");
        mvc.perform(post("/api/cognition/test-stream")).andExpect(status().isUnauthorized());
    }

    @Test
    void asyncDispatchWithoutEstablishedAuthenticationIsNotPublic() throws Exception {
        mvc.perform(post("/api/cognition/test-stream").with(request -> {
                    request.setDispatcherType(DispatcherType.ASYNC);
                    return request;
                }))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void invalidTokenDoesNotStartStreaming() throws Exception {
        when(tokenProvider.parseClaims("invalid")).thenThrow(new MalformedJwtException("invalid"));
        mvc.perform(post("/api/cognition/test-stream").header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized()).andExpect(request().asyncNotStarted());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtAccessAuthentication.class, StreamController.class})
    static class TestConfig {
        @Bean
        UserMapper users() {
            UserMapper users = mock(UserMapper.class);
            when(users.selectById(42L)).thenReturn(User.builder()
                    .id(42L).tenantId(7L).username("alice").status(1).build());
            return users;
        }

        @Bean
        RoleMapper roles() {
            return mock(RoleMapper.class);
        }

        @Bean
        JwtTokenProvider tokenProvider() {
            return mock(JwtTokenProvider.class);
        }

        @Bean
        JwtRevocationService revocationService() {
            return mock(JwtRevocationService.class);
        }
    }

    @RestController
    static class StreamController {
        @PostMapping(value = "/api/cognition/test-stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        StreamingResponseBody stream() {
            return output -> {
                String username = SecurityContextHolder.getContext().getAuthentication().getName();
                output.write(("event: done\ndata: " + username + "\n\n").getBytes(StandardCharsets.UTF_8));
                output.flush();
            };
        }
    }
}
