package com.swiftdrop.auth.service;

import java.util.Locale;
import org.springframework.dao.DataIntegrityViolationException;
import com.swiftdrop.auth.exception.GoogleTokenValidationException;
import com.swiftdrop.auth.exception.InvalidCredentialsException;
import com.swiftdrop.auth.exception.DuplicateEmailException;
import com.swiftdrop.auth.dto.request.LoginRequest;
import com.swiftdrop.auth.dto.request.RegisterRequest;
import com.swiftdrop.auth.dto.response.AuthResponse;
import com.swiftdrop.auth.entity.Role;
import com.swiftdrop.auth.entity.User;
import com.swiftdrop.auth.repository.UserRepository;
import com.swiftdrop.auth.security.JwtUtil;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import com.swiftdrop.auth.dto.request.GoogleAuthRequest;
import com.swiftdrop.auth.dto.response.TokenStateResponse;
import com.swiftdrop.auth.dto.response.UserAdminResponse;
import com.swiftdrop.auth.dto.response.UserStatsResponse;
import com.swiftdrop.auth.exception.AccountDeactivatedException;
import com.swiftdrop.auth.exception.ResourceNotFoundException;
import com.swiftdrop.auth.exception.TokenRefreshRefusedException;
import com.swiftdrop.auth.security.GoogleTokenVerifier;
import com.swiftdrop.auth.security.GoogleUserClaims;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final GoogleTokenVerifier googleTokenVerifier;
    private long maxSessionMs = 7L * 24 * 60 * 60 * 1000;

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       JwtUtil jwtUtil) {
        this(userRepository, passwordEncoder, jwtUtil, null);
    }

    @Autowired
    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       JwtUtil jwtUtil,
                       GoogleTokenVerifier googleTokenVerifier) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtUtil = jwtUtil;
        this.googleTokenVerifier = googleTokenVerifier;
    }

    /** How long after sign-in a session may be renewed (jwt.max-session-ms, default 7 days). */
    @Autowired(required = false)
    public void setMaxSessionMs(@Value("${jwt.max-session-ms:604800000}") long maxSessionMs) {
        this.maxSessionMs = maxSessionMs;
    }


    /** Emails are compared and stored trimmed and lower-cased (D14). */
    public static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * The account for an already normalised email. Accounts stored before normalisation may differ in case, so
     * fall back to a case-insensitive match, but only when it is unambiguous: if older rows differ only in case,
     * no account is chosen (sign-in fails the same way as an unknown email) rather than picking one.
     */
    private Optional<User> findByEmailAnyCase(String email) {
        if (email == null || email.isEmpty()) {
            return Optional.empty();
        }
        var exact = userRepository.findByEmail(email);
        if (exact.isPresent()) {
            return exact;
        }
        var matches = userRepository.findAllByEmailIgnoreCase(email);
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    // ── Register ─────────────────────────────────────────────

    public AuthResponse register(RegisterRequest request) {
        // 1. Duplicate email check, ignoring case and surrounding spaces (D14)
        String email = normalizeEmail(request.getEmail());
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new DuplicateEmailException();
        }

        // 2. Resolve the requested role. admin is never self-assignable; courier and
        //    dispatcher accounts start inactive until an admin activates them.
        Role role = resolveSignupRole(request.getRole());
        boolean pendingApproval = role.requiresApproval();

        String hashedPassword = passwordEncoder.encode(request.getPassword());
        User user = new User(
                request.getName(),
                email,
                hashedPassword,
                request.getPhone(),
                role,
                !pendingApproval
        );
        try {
            userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            // Another request may have registered this email after the check above.
            if (userRepository.existsByEmailIgnoreCase(email)) {
                throw new DuplicateEmailException();
            }
            throw ex;
        }

        // 3. A pending account gets no token: it cannot act until approved.
        if (pendingApproval) {
            AuthResponse response = buildAuthResponse(null, user);
            response.setPendingApproval(true);
            return response;
        }
        String token = issueToken(user, Instant.now());
        return buildAuthResponse(token, user);
    }

    // ── Login ────────────────────────────────────────────────

    public AuthResponse login(LoginRequest request) {
        // 1. Find user — deliberately use the same error message for both
        //    "user not found" and "wrong password" to prevent user enumeration
        User user = findByEmailAnyCase(normalizeEmail(request.getEmail()))
                .orElseThrow(InvalidCredentialsException::new);

        // 2. Verify password
        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            throw new InvalidCredentialsException();
        }

        // 3. Check active account status (checked only after the password, so it reveals nothing to a guesser)
        if (!user.isActive()) {
            String message = user.getRole().requiresApproval()
                    ? "Your account is not active yet. Courier and dispatcher accounts must be approved by an admin before you can log in."
                    : "Account is deactivated. Please contact support.";
            throw new AccountDeactivatedException(message);
        }

        // 4. Generate JWT and return response
        String token = issueToken(user, Instant.now());
        return buildAuthResponse(token, user);
    }

    // ── Google OAuth 2.0 ─────────────────────────────────────

    @Transactional
    public AuthResponse authenticateWithGoogle(GoogleAuthRequest request) {
        if (googleTokenVerifier == null) {
            throw new IllegalStateException("Google OAuth 2.0 is not configured on this server.");
        }

        if (request == null || request.getIdToken() == null || request.getIdToken().isBlank()) {
            throw new IllegalArgumentException("Google ID token is required.");
        }

        // 1. Cryptographically verify the Google token
        GoogleUserClaims claims = googleTokenVerifier.verify(request.getIdToken());

        // 2. Verified email check
        if (!claims.emailVerified()) {
            throw new GoogleTokenValidationException("Google account email is not verified.");
        }

        String googleSub = claims.subject();
        String email = normalizeEmail(claims.email());

        // 3. Check if user exists by provider identity
        User user = userRepository.findByProviderAndProviderId("google", googleSub).orElse(null);

        if (user != null) {
            // Existing Google-linked user
            if (!user.isActive()) {
                throw new AccountDeactivatedException("Account is deactivated. Please contact support.");
            }
        } else {
            // Check if user exists by email (Account Linking scenario)
            user = findByEmailAnyCase(email).orElse(null);

            if (user != null) {
                // Account already exists with this email
                if (!user.isActive()) {
                    throw new AccountDeactivatedException("Account is deactivated. Please contact support.");
                }

                // If user is already linked to a DIFFERENT provider identity, prevent collision/takeover
                if (user.getProviderId() != null && !user.getProviderId().equals(googleSub)) {
                    throw new GoogleTokenValidationException("This account is already linked to a different provider identity.");
                }

                // Ensure this Google identity is not already linked to another account
                if (userRepository.existsByProviderAndProviderId("google", googleSub)) {
                    throw new GoogleTokenValidationException("This Google identity is already linked to another account.");
                }

                // Registration does not verify the email, so whoever created this account may not own the address.
                // Google has now proved who does: the old password and every token issued before this stop working.
                // The role is kept.
                user.setPassword(unusablePasswordHash());
                user.revokeIssuedTokens();
                user.setProvider("google");
                user.setProviderId(googleSub);
                try {
                    user = userRepository.saveAndFlush(user);
                } catch (DataIntegrityViolationException ex) {
                    user = userRepository.findByProviderAndProviderId("google", googleSub)
                            .or(() -> findByEmailAnyCase(email))
                            .orElseThrow(() -> ex);
                    if (!user.isActive()) {
                        throw new AccountDeactivatedException("Account is deactivated. Please contact support.");
                    }
                }
            } else {
                // New registration via Google: Assign default CUSTOMER role
                String name = (claims.name() != null && !claims.name().isBlank())
                        ? claims.name().trim()
                        : email.split("@")[0];

                // Generate secure random unusable password hash so schema non-null constraint is satisfied
                user = new User(
                        name,
                        email,
                        unusablePasswordHash(),
                        null,
                        Role.customer,
                        true,
                        "google",
                        googleSub
                );
                try {
                    user = userRepository.saveAndFlush(user);
                } catch (DataIntegrityViolationException ex) {
                    user = userRepository.findByProviderAndProviderId("google", googleSub)
                            .or(() -> findByEmailAnyCase(email))
                            .orElseThrow(() -> ex);
                    if (!user.isActive()) {
                        throw new AccountDeactivatedException("Account is deactivated. Please contact support.");
                    }
                }
            }
        }

        // 4. Issue SwiftDrop application JWT
        String token = issueToken(user, Instant.now());
        return buildAuthResponse(token, user);
    }


    // ── Admin User Management ────────────────────────────────

    public Page<UserAdminResponse> getUsers(
            String query, String roleStr, Boolean active, Pageable pageable) {
        Role role = null;
        if (roleStr != null && !roleStr.isBlank() && !roleStr.equalsIgnoreCase("all")) {
            role = Role.fromString(roleStr);
        }
        String cleanQuery = (query != null && !query.isBlank()) ? query.trim() : null;

        if (cleanQuery == null && role == null && active == null) {
            return userRepository.findAll(pageable).map(this::toAdminResponse);
        }

        String searchPattern = cleanQuery != null ? "%" + escapeLike(cleanQuery.toLowerCase(Locale.ROOT)) + "%" : null;
        return userRepository.searchUsers(searchPattern, role, active, pageable)
                .map(this::toAdminResponse);
    }

    public UserAdminResponse getUserById(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        return toAdminResponse(user);
    }

    @Transactional
    public UserAdminResponse updateUserStatus(String userId, boolean active, String callerUserId) {
        if (userId.equals(callerUserId) && !active) {
            throw new IllegalArgumentException("Admins cannot deactivate their own account.");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        if (user.isActive() != active) {
            // D25: tokens issued before the deactivation stop working and reactivation does not bring them back.
            // Reactivating bumps the version too, so tokens issued after it are newer than anything the gateway
            // cached while the account was inactive, and it re-reads the state instead of refusing them.
            user.revokeIssuedTokens();
        }
        user.setActive(active);
        User saved = userRepository.save(user);
        return toAdminResponse(saved);
    }

    @Transactional
    public UserAdminResponse updateUserRole(String userId, String newRoleStr, String callerUserId) {
        Role newRole = Role.fromString(newRoleStr);
        if (newRole == null) {
            throw new IllegalArgumentException("Invalid role: " + newRoleStr);
        }
        if (userId.equals(callerUserId)) {
            throw new IllegalArgumentException("Admins cannot modify their own role.");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        if (user.getRole() != newRole) {
            // D25: a token still names the old role, so tokens issued before the change stop working.
            user.revokeIssuedTokens();
        }
        user.setRole(newRole);
        User saved = userRepository.save(user);
        return toAdminResponse(saved);
    }

    public UserStatsResponse getUserStats() {
        long total = userRepository.count();
        long active = userRepository.countByActive(true);
        long deactivated = userRepository.countByActive(false);
        long customers = userRepository.countByRole(Role.customer);
        long merchants = userRepository.countByRole(Role.merchant);
        long couriers = userRepository.countByRole(Role.courier);
        long dispatchers = userRepository.countByRole(Role.dispatcher);
        long admins = userRepository.countByRole(Role.admin);
        return new UserStatsResponse(
                total, active, deactivated, customers, merchants, couriers, dispatchers, admins);
    }

    private UserAdminResponse toAdminResponse(User user) {
        return new UserAdminResponse(
                user.getId(),
                user.getName(),
                user.getEmail(),
                user.getPhone(),
                user.getRole().name().toLowerCase(),
                user.isActive(),
                user.isActive() ? "ACTIVE" : "DEACTIVATED",
                user.getCreatedAt()
        );
    }

    // ── Token renewal and revocation state (D25) ─────────────

    /**
     * A fresh token for a still-valid one, so a 1-hour token does not sign people out every hour. Refused when the
     * account is gone or inactive, when the token predates a revocation (older token version), and once the session
     * is older than its cap: then the user signs in again.
     */
    @Transactional(readOnly = true)
    public AuthResponse refresh(String userId, int tokenVersion, Instant authTime) {
        User user = userRepository.findById(userId).orElse(null);
        if (user == null || !user.isActive()) {
            throw new TokenRefreshRefusedException("Your account is not active. Please sign in again.");
        }
        if (tokenVersion < user.getTokenVersion()) {
            throw new TokenRefreshRefusedException("Your session was ended because your account changed. Please sign in again.");
        }
        if (authTime.plusMillis(maxSessionMs).isBefore(Instant.now())) {
            throw new TokenRefreshRefusedException("Your session has expired. Please sign in again.");
        }
        return buildAuthResponse(issueToken(user, authTime), user);
    }

    /** What the gateway needs to accept or refuse a token: is the account active, and its current token version. */
    @Transactional(readOnly = true)
    public Optional<TokenStateResponse> tokenState(String userId) {
        return userRepository.findById(userId)
                .map(u -> new TokenStateResponse(u.isActive(), u.getTokenVersion()));
    }

    /** A random hash nobody knows the password for, because the column is not nullable. */
    private String unusablePasswordHash() {
        return passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /** Makes % and _ in a search match themselves (the query declares '\\' as its escape character). */
    private static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private String issueToken(User user, Instant authTime) {
        return jwtUtil.generateToken(user.getId(), user.getEmail(), user.getRole().name(), user.getTokenVersion(), authTime);
    }

    // ── Helpers ──────────────────────────────────────────────

    private static Role resolveSignupRole(String requested) {
        if (requested == null || requested.isBlank()) {
            return Role.customer;
        }
        Role role;
        try {
            role = Role.fromString(requested);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid role. Choose customer, merchant, courier or dispatcher.");
        }
        if (!role.isSelfRegistrable()) {
            throw new IllegalArgumentException("This role cannot be chosen at signup.");
        }
        return role;
    }

    private AuthResponse buildAuthResponse(String token, User user) {
        // Role is lowercased to match the frontend UserRole union type
        return new AuthResponse(
                token,
                user.getId(),
                user.getName(),
                user.getEmail(),
                user.getRole().name().toLowerCase()
        );
    }
}

