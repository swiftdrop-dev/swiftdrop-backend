package com.swiftdrop.auth.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public class LoginRequest {

    @NotBlank(message = "Email is required")
    @Email(message = "Invalid email address")
    private String email;

    @NotBlank(message = "Password is required")
    private String password;

    public LoginRequest() {}

    public LoginRequest(String email, String password) {
        this.email = com.swiftdrop.auth.service.AuthService.normalizeEmail(email);
        this.password = password;
    }

    public String getEmail() { return email; }
    /** Trimmed and lower-cased before validation (D14). */
    public void setEmail(String email) { this.email = com.swiftdrop.auth.service.AuthService.normalizeEmail(email); }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
}

