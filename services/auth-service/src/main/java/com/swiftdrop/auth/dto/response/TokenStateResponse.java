package com.swiftdrop.auth.dto.response;

/** D25: whether the account is active and its current token version, for the API gateway's token check. */
public record TokenStateResponse(boolean active, int tokenVersion) {
}
