package com.swiftdrop.gateway.security;

import java.util.Optional;

/** D25: where the gateway reads an account's token state (auth-service's internal endpoint). */
public interface TokenStateSource {

    /**
     * The account's state, or empty when the account does not exist.
     *
     * @throws TokenStateUnavailableException when auth-service cannot answer
     */
    Optional<TokenState> fetch(String userId);
}
