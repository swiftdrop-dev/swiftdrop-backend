package com.swiftdrop.merchant.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

/** The uploaded bytes of a KYC document (merchant_document_files). */
@Entity
@Table(name = "merchant_document_files")
public class MerchantDocumentFile {

    @Id
    @Column(name = "document_id")
    private UUID documentId;

    @Column(name = "content", nullable = false)
    private byte[] content;

    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    protected MerchantDocumentFile() {
    }

    public MerchantDocumentFile(UUID documentId, byte[] content, String sha256) {
        this.documentId = documentId;
        this.content = content;
        this.sha256 = sha256;
    }

    public UUID getDocumentId() {
        return documentId;
    }

    public byte[] getContent() {
        return content;
    }

    public String getSha256() {
        return sha256;
    }
}
