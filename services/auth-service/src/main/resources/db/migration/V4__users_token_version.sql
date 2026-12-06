-- =============================================================================
-- SwiftDrop Auth Service Schema
-- Database: auth_db
-- Version: V4
-- Description: D25. Token version: every access token carries it as the "tv" claim; deactivating an account or
--              changing its role increments it, and the gateway refuses tokens with an older version.
--              Additive; existing tokens have no "tv" and count as version 0, so nobody is signed out at rollout.
-- =============================================================================

ALTER TABLE users ADD COLUMN IF NOT EXISTS token_version INTEGER NOT NULL DEFAULT 0;
