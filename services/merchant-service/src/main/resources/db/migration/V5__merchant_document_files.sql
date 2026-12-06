-- =============================================================================
-- Version: V5
-- Description: KYC document files uploaded through the onboarding console.
-- The bytes live next to their merchant_documents row (at most 5 MB each);
-- merchant_documents.file_url points at the owner/admin-only download endpoint.
-- =============================================================================

CREATE TABLE IF NOT EXISTS merchant_document_files (
    document_id UUID PRIMARY KEY,
    content BYTEA NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    CONSTRAINT fk_document_files_document FOREIGN KEY (document_id) REFERENCES merchant_documents (id) ON DELETE CASCADE
);
