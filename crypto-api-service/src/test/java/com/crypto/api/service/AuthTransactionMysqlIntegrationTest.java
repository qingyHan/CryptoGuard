package com.crypto.api.service;

import com.alibaba.druid.pool.DruidDataSource;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.dto.auth.LoginRequest;
import com.crypto.api.entity.RefreshToken;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RefreshTokenMapper;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.TenantMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.repository.UserRoleMapper;
import com.crypto.api.security.JwtAccessAuthentication;
import com.crypto.api.security.JwtRevocationService;
import com.crypto.api.security.JwtTokenProvider;
import com.crypto.api.security.SecurityConfigProperties;
import com.crypto.api.security.RevocationStoreUnavailableException;
import com.crypto.common.utils.DateTimeUtil;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 真实单连接池和 MySQL 事务；吊销存储用可阻塞的端口替身验证资源边界。 */
@EnabledIfSystemProperty(named = "test.alert.mysql.url", matches = ".+")
@Timeout(120)
class AuthTransactionMysqlIntegrationTest {
    @ParameterizedTest
    @ValueSource(strings = {"login", "refresh", "logout", "logoutAll"})
    void remoteRevocationDoesNotHoldDatabaseResources(String operation) throws Exception {
        try (var fixture = new Fixture()) {
            AuthTokenResponse original = fixture.login();
            doAnswer(call -> {
                fixture.assertDatabaseReleased();
                return null;
            }).when(fixture.revocation).requireAvailable();
            doAnswer(call -> {
                fixture.assertDatabaseReleased();
                return null;
            }).when(fixture.revocation).revoke(any(), any());
            doAnswer(call -> {
                fixture.assertDatabaseReleased();
                return null;
            }).when(fixture.revocation).revokeAllForUser(any(), any(), any());
            switch (operation) {
                case "login" -> fixture.login();
                case "refresh" -> fixture.service.refresh(original.getRefreshToken());
                case "logout" -> fixture.service.logout(original.getRefreshToken(), original.getAccessToken());
                case "logoutAll" -> fixture.service.logoutAll(fixture.user.getId());
                default -> throw new AssertionError(operation);
            }
        }
    }

    @Test
    void failedReplacementRollsBackRevocationAndAllowsRetry() throws Exception {
        try (var fixture = new Fixture()) {
            var original = fixture.login();
            var faulty = mock(RefreshTokenMapper.class, delegatesTo(fixture.tokens));
            doThrow(new DataAccessResourceFailureException("synthetic insert failure"))
                    .when(faulty).insert(any(RefreshToken.class));
            var service = fixture.service(faulty);
            assertThrows(DataAccessResourceFailureException.class, () -> service.refresh(original.getRefreshToken()));
            var request = new LoginRequest();
            request.setUsername(fixture.user.getUsername());
            request.setPassword("synthetic");
            assertThrows(DataAccessResourceFailureException.class, () -> service.login(request));
            assertEquals(1, fixture.activeTokens());
            assertEquals(0, fixture.jdbc.queryForObject("SELECT revoked FROM refresh_tokens WHERE user_id = ?",
                    Integer.class, fixture.user.getId()));
            var replacement = fixture.service.refresh(original.getRefreshToken());
            assertNotEquals(original.getRefreshToken(), replacement.getRefreshToken());
            assertEquals(1, fixture.activeTokens());
            assertThrows(BadCredentialsException.class, () -> fixture.service.refresh(original.getRefreshToken()));
            assertNull(new JwtAccessAuthentication(fixture.jwt, fixture.revocation, fixture.users, fixture.roles)
                    .authenticate(original.getRefreshToken()), "refresh 凭据不能用于访问认证");
        }
    }

    @Test
    void concurrentRotationHasOneWinnerAndOneActiveReplacement() throws Exception {
        try (var fixture = new Fixture(); var pool = Executors.newFixedThreadPool(2)) {
            var original = fixture.login();
            var barrier = new CyclicBarrier(2);
            doAnswer(call -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertFalse(TransactionSynchronizationManager.isSynchronizationActive());
                barrier.await(10, TimeUnit.SECONDS);
                return null;
            }).when(fixture.revocation).requireAvailable();
            java.util.concurrent.Callable<Boolean> rotate = () -> {
                try {
                    fixture.service.refresh(original.getRefreshToken());
                    return true;
                } catch (BadCredentialsException alreadyRotated) {
                    return false;
                }
            };
            var first = pool.submit(rotate);
            var second = pool.submit(rotate);
            assertNotEquals(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
            assertEquals(1, fixture.activeTokens());
            assertEquals(2, fixture.jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?",
                    Integer.class, fixture.user.getId()));
            verify(fixture.revocation, never()).revoke(any(), any());
        }
    }

    @Test
    void unavailableRedisKeepsOldRefreshUsableAndTransactionalCallersAreRejected() throws Exception {
        try (var fixture = new Fixture()) {
            var original = fixture.login();
            doThrow(new RevocationStoreUnavailableException("synthetic unavailable", null))
                    .when(fixture.revocation).requireAvailable();
            assertThrows(RevocationStoreUnavailableException.class, () -> fixture.service.refresh(original.getRefreshToken()));
            assertThrows(RevocationStoreUnavailableException.class, fixture::login);
            assertEquals(1, fixture.activeTokens());
            assertEquals(1, fixture.jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?",
                    Integer.class, fixture.user.getId()));
            doNothing().when(fixture.revocation).requireAvailable();
            assertThrows(IllegalTransactionStateException.class, () -> new TransactionTemplate(fixture.manager)
                    .execute(tx -> fixture.login()));
            assertThrows(IllegalTransactionStateException.class, () -> new TransactionTemplate(fixture.manager)
                    .execute(tx -> fixture.service.refresh(original.getRefreshToken())));
            assertThrows(IllegalTransactionStateException.class, () -> new TransactionTemplate(fixture.manager)
                    .execute(tx -> { fixture.service.logout(original.getRefreshToken()); return null; }));
            assertThrows(IllegalTransactionStateException.class, () -> new TransactionTemplate(fixture.manager)
                    .execute(tx -> { fixture.service.logoutAll(fixture.user.getId()); return null; }));
            var synchronizationOnly = new TransactionTemplate(fixture.manager);
            synchronizationOnly.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_SUPPORTS);
            assertThrows(IllegalTransactionStateException.class, () -> synchronizationOnly.execute(tx -> fixture.login()));
            assertNotNull(fixture.service.refresh(original.getRefreshToken()));
        }
    }

    private static final class Fixture implements AutoCloseable {
        final DruidDataSource dataSource = new DruidDataSource();
        final JwtRevocationService revocation = mock(JwtRevocationService.class);
        final JwtTokenProvider jwt;
        final JdbcTemplate jdbc;
        final DataSourceTransactionManager manager;
        final RefreshTokenMapper tokens;
        final UserMapper users;
        final RoleMapper roles;
        final User user;
        final AuthService service;

        Fixture() throws Exception {
            dataSource.setUrl(System.getProperty("test.alert.mysql.url"));
            dataSource.setUsername(System.getProperty("test.alert.mysql.user", "root"));
            dataSource.setPassword(System.getProperty("test.alert.mysql.password"));
            dataSource.setMaxActive(2);
            dataSource.setMaxWait(1000);
            Flyway.configure().dataSource(dataSource).locations("filesystem:"
                    + Path.of("..", "docker", "mysql", "migrations").toAbsolutePath()).load().migrate();
            dataSource.setMaxActive(1);
            var config = new MybatisConfiguration();
            config.setMapUnderscoreToCamelCase(true);
            config.setCacheEnabled(false);
            config.addMapper(RefreshTokenMapper.class);
            config.addMapper(UserMapper.class);
            config.addMapper(RoleMapper.class);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setConfiguration(config);
            factory.setDataSource(dataSource);
            var session = new SqlSessionTemplate(factory.getObject());
            tokens = session.getMapper(RefreshTokenMapper.class);
            users = session.getMapper(UserMapper.class);
            roles = session.getMapper(RoleMapper.class);
            jdbc = new JdbcTemplate(dataSource);
            manager = new DataSourceTransactionManager(dataSource);
            var properties = new SecurityConfigProperties();
            properties.getJwt().setSecret("synthetic-test-signing-key-with-at-least-32-bytes");
            jwt = new JwtTokenProvider(properties);
            user = User.builder().tenantId(1L).username("auth-" + UUID.randomUUID()).passwordHash("synthetic")
                    .status(1).createdAt(DateTimeUtil.nowUtc()).updatedAt(DateTimeUtil.nowUtc()).build();
            assertEquals(1, users.insert(user));
            service = service(tokens);
        }

        AuthService service(RefreshTokenMapper mapper) {
            var target = new AuthService(mock(AuthenticationManager.class), users, roles,
                    mock(UserRoleMapper.class), mock(TenantMapper.class), mapper, jwt,
                    mock(PasswordEncoder.class), revocation, manager);
            var proxy = new ProxyFactory(target);
            proxy.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
            return (AuthService) proxy.getProxy();
        }

        AuthTokenResponse login() {
            var request = new LoginRequest();
            request.setUsername(user.getUsername());
            request.setPassword("synthetic");
            return service.login(request);
        }

        int activeTokens() {
            return jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked = 0",
                    Integer.class, user.getId());
        }

        void assertDatabaseReleased() throws Exception {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertFalse(TransactionSynchronizationManager.isSynchronizationActive());
            assertEquals(0, dataSource.getActiveCount());
            try (var worker = Executors.newSingleThreadExecutor()) {
                assertEquals(1, worker.submit(() -> jdbc.queryForObject("SELECT 1", Integer.class))
                        .get(3, TimeUnit.SECONDS));
            }
        }

        @Override
        public void close() {
            jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", user.getId());
            users.deleteById(user.getId());
            dataSource.close();
        }
    }
}
