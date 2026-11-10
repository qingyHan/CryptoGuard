package com.crypto.api.security;

import com.crypto.api.entity.Role;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.UserMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@Component
public class JwtAccessAuthentication {

    private final JwtTokenProvider tokens;
    private final JwtRevocationService revocation;
    private final UserMapper users;
    private final RoleMapper roles;

    public JwtAccessAuthentication(JwtTokenProvider tokens, JwtRevocationService revocation,
            UserMapper users, RoleMapper roles) {
        this.tokens = tokens;
        this.revocation = revocation;
        this.users = users;
        this.roles = roles;
    }

    /** JWT 证明用户身份，租户和角色以当前账户为准。 */
    public Access authenticate(String token) {
        Claims claims;
        Long userId;
        String jti;
        try {
            claims = tokens.parseClaims(token);
            jti = claims.getId();
            Object id = claims.get(JwtTokenProvider.CLAIM_USER_ID);
            userId = id == null ? null : Long.valueOf(id.toString());
            if (!JwtTokenProvider.TOKEN_TYPE_ACCESS.equals(claims.get(JwtTokenProvider.CLAIM_TOKEN_TYPE, String.class))
                    || jti == null || jti.isBlank() || userId == null || userId <= 0) {
                return null;
            }
        } catch (JwtException | IllegalArgumentException invalid) {
            return null;
        }
        if (revocation.isRevoked(jti) || revocation.isRevokedForUser(userId, claims.getIssuedAt())) {
            return null;
        }
        Date expiration = claims.getExpiration();
        if (expiration == null) {
            return null;
        }
        AuthContext account = currentAccount(userId);
        if (account == null) {
            return null;
        }
        var authentication = new UsernamePasswordAuthenticationToken(account.getUsername(), null,
                account.getRoles().stream().map(SimpleGrantedAuthority::new).toList());
        authentication.setDetails(account);
        Date issuedAt = claims.getIssuedAt();
        return new Access(authentication, account, jti, expiration.getTime(),
                issuedAt == null ? null : issuedAt.toInstant().getEpochSecond());
    }

    public AuthContext currentAccount(Long userId) {
        User user = users.selectById(userId);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())
                || user.getTenantId() == null || user.getTenantId() <= 0
                || user.getUsername() == null || user.getUsername().isBlank()) {
            return null;
        }
        List<String> authorities = roles.selectRolesByUserId(userId).stream()
                .map(Role::getRoleCode).filter(Objects::nonNull).map(String::trim).filter(role -> !role.isEmpty())
                .map(role -> role.toUpperCase(Locale.ROOT))
                .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role)
                .distinct().sorted().toList();
        return AuthContext.builder().userId(userId).tenantId(user.getTenantId())
                .username(user.getUsername()).roles(authorities.isEmpty() ? List.of("ROLE_USER") : authorities).build();
    }

    public record Access(UsernamePasswordAuthenticationToken authentication, AuthContext account,
                         String jti, long expiresAtMs, Long issuedAtSecond) {
    }
}
