package com.swiftdrop.auth.entity;

import java.util.Locale;

public enum Role {
    customer,
    merchant,
    courier,
    dispatcher,
    admin;

    /** Roles a person may pick for themselves at signup. admin is never self-assignable. */
    public boolean isSelfRegistrable() {
        return this != admin;
    }

    /**
     * Operational roles see other people's addresses and phone numbers, so a self-registered
     * account stays inactive until an admin activates it.
     */
    public boolean requiresApproval() {
        return this == courier || this == dispatcher;
    }

    public static Role fromString(String value) {
        if (value == null) return null;
        return Role.valueOf(value.trim().toLowerCase(Locale.ROOT));
    }
}


