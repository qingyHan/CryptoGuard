package com.crypto.api.security;

import com.crypto.api.entity.Role;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.UserMapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class RoleCodesTest {
    @ParameterizedTest
    @CsvSource({"ROLE_ADMIN,true", "ROLE_admin,true", "ADMIN,true", "admin,true", "ROLE_OPS,false", "ROLE_USER,false",
            "role_admin,true", "ROLE_ADMİN,false", "ROLE_ADMIN_SUFFIX,false", "'ROLE_USER,ROLE_ADMIN',false"})
    void persistedRolesUseTheSameNormalizationAndAuthorizationAsTheAuthenticationChain(String persisted, boolean admin) {
        String normalized = RoleCodes.normalize(persisted);
        var context = AuthContext.builder().roles(List.of(normalized)).build();
        assertEquals(admin, context.hasRole("ADMIN"));
        var authentication = UsernamePasswordAuthenticationToken.authenticated("synthetic-reader", null,
                List.of(new SimpleGrantedAuthority(normalized)));
        assertEquals(admin, AuthorityAuthorizationManager.hasRole("ADMIN").authorize(() -> authentication, new Object()).isGranted());
        assertEquals(normalized, RoleCodes.normalize(normalized));
        var users = mock(UserMapper.class);
        var roles = mock(RoleMapper.class);
        var user = User.builder().id(7L).tenantId(3L).username("synthetic-reader").passwordHash("unused").status(1).build();
        when(users.selectOne(any())).thenReturn(user);
        when(users.selectById(7L)).thenReturn(user);
        when(roles.selectRolesByUserId(7L)).thenReturn(List.of(Role.builder().roleCode(persisted).build()));
        var loaded = new CustomUserDetailsService(users, roles).loadUserByUsername(user.getUsername());
        assertEquals(List.of(new SimpleGrantedAuthority(normalized)), List.copyOf(loaded.getAuthorities()));
        assertEquals(List.of(normalized), new JwtAccessAuthentication(mock(JwtTokenProvider.class),
                mock(JwtRevocationService.class), users, roles).currentAccount(7L).getRoles());
    }

    @Test
    void canonicalAuthoritiesDoNotDependOnTheJvmLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals("ROLE_ADMIN", RoleCodes.normalize("admin"));
            assertEquals("ROLE_ADMIN", RoleCodes.normalize("role_admin"));
            assertEquals("ROLE_USER", RoleCodes.normalize("user"));
            assertEquals("ROLE_ADMIN", RoleCodes.normalize("  role_admin  "));
        } finally {
            Locale.setDefault(previous);
        }
    }
}
