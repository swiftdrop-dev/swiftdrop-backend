package com.swiftdrop.tracking.security;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import java.time.Instant;
import java.util.Locale;


public final class UserPrincipal implements UserDetails {

    private final UUID id;
    private final String email;
    private final String role;
    private final Instant expiresAt;

    public UserPrincipal(UUID id, String email, String role) {
        this(id, email, role, null);
    }

    public UserPrincipal(UUID id, String email, String role, Instant expiresAt) {
        this.id = id;
        this.email = email;
        this.role = role;
        this.expiresAt = expiresAt;
    }

    public UUID getId() { return id; }

    public String getEmail() { return email; }

    public String getRole() { return role; }

    //Expiry of the bearer token that established this identity; long-lived streams close at this instant
    public Instant getExpiresAt() { return expiresAt; }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase(Locale.ROOT)));
    }

    @Override public String getPassword() { return ""; }
    @Override public String getUsername() { return email != null ? email : (id != null ? id.toString() : ""); }
    @Override public boolean isAccountNonExpired() { return true; }
    @Override public boolean isAccountNonLocked() { return true; }
    @Override public boolean isCredentialsNonExpired() { return true; }
    @Override public boolean isEnabled() { return true; }
}
