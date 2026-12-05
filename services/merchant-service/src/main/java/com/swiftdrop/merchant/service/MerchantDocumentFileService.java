package com.swiftdrop.merchant.service;

import com.swiftdrop.merchant.dto.response.MerchantDocumentResponse;
import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantDocument;
import com.swiftdrop.merchant.entity.MerchantDocumentFile;
import com.swiftdrop.merchant.entity.enums.DocumentType;
import com.swiftdrop.merchant.exception.ResourceNotFoundException;
import com.swiftdrop.merchant.mapper.MerchantMapper;
import com.swiftdrop.merchant.repository.MerchantDocumentFileRepository;
import com.swiftdrop.merchant.repository.MerchantDocumentRepository;
import com.swiftdrop.merchant.repository.MerchantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * KYC document files uploaded from the onboarding console. The type is decided from the file's own bytes
 * (PDF, JPEG or PNG), never from its name or the browser's content type, and files over 5 MB are refused.
 */
@Service
public class MerchantDocumentFileService {

    private static final Logger log = LoggerFactory.getLogger(MerchantDocumentFileService.class);

    public static final long MAX_BYTES = 5L * 1024 * 1024;

    private final MerchantRepository merchantRepository;
    private final MerchantDocumentRepository documentRepository;
    private final MerchantDocumentFileRepository fileRepository;
    private final MerchantMapper merchantMapper;

    public MerchantDocumentFileService(MerchantRepository merchantRepository,
                                       MerchantDocumentRepository documentRepository,
                                       MerchantDocumentFileRepository fileRepository,
                                       MerchantMapper merchantMapper) {
        this.merchantRepository = merchantRepository;
        this.documentRepository = documentRepository;
        this.fileRepository = fileRepository;
        this.merchantMapper = merchantMapper;
    }

    /** A stored document file as it is served back. */
    public record StoredFile(String fileName, String mimeType, byte[] content) {
    }

    @Transactional
    public MerchantDocumentResponse upload(UUID merchantId, DocumentType documentType, String originalName, byte[] content) {
        if (documentType == null) {
            throw new IllegalArgumentException("Document type is required");
        }
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("The document file is empty");
        }
        if (content.length > MAX_BYTES) {
            throw new IllegalArgumentException("The document is larger than 5 MB");
        }
        String mimeType = detectMimeType(content);
        if (mimeType == null) {
            throw new IllegalArgumentException("Upload a PDF, JPEG or PNG file");
        }
        Merchant merchant = merchantRepository.findById(merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Merchant not found with ID: " + merchantId));

        MerchantDocument document = new MerchantDocument();
        document.setMerchant(merchant);
        document.setDocumentType(documentType);
        document.setFileName(safeFileName(originalName, mimeType));
        document.setMimeType(mimeType);
        document.setFileSizeBytes((long) content.length);
        // Replaced with the download path once the id is known; the column is NOT NULL.
        document.setFileUrl("pending");
        MerchantDocument saved = documentRepository.save(document);
        saved.setFileUrl(downloadPath(merchantId, saved.getId()));
        fileRepository.save(new MerchantDocumentFile(saved.getId(), content, sha256(content)));
        log.info("Stored KYC document file [id={}, type={}, bytes={}] for merchant {}",
                saved.getId(), documentType, content.length, merchantId);
        return merchantMapper.toDocumentResponse(saved);
    }

    @Transactional(readOnly = true)
    public StoredFile download(UUID merchantId, UUID documentId) {
        MerchantDocument document = documentRepository.findById(documentId)
                .filter(d -> d.getMerchant() != null && merchantId.equals(d.getMerchant().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Document not found"));
        MerchantDocumentFile file = fileRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("This document has no uploaded file"));
        return new StoredFile(document.getFileName(), document.getMimeType(), file.getContent());
    }

    static String downloadPath(UUID merchantId, UUID documentId) {
        return "/api/v1/merchants/onboarding/" + merchantId + "/documents/" + documentId + "/file";
    }

    static String detectMimeType(byte[] b) {
        if (startsWith(b, 0x25, 0x50, 0x44, 0x46, 0x2D)) return "application/pdf";       // %PDF-
        if (startsWith(b, 0xFF, 0xD8, 0xFF)) return "image/jpeg";
        if (startsWith(b, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) return "image/png";
        return null;
    }

    private static boolean startsWith(byte[] b, int... prefix) {
        if (b.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if ((b[i] & 0xFF) != prefix[i]) return false;
        }
        return true;
    }

    /** Keeps only a plain base name (no path, no control or quote characters) with the extension of the real type. */
    static String safeFileName(String original, String mimeType) {
        String extension = switch (mimeType) {
            case "application/pdf" -> ".pdf";
            case "image/jpeg" -> ".jpg";
            default -> ".png";
        };
        String base = original == null ? "" : original.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        base = base.replaceAll("[^A-Za-z0-9 ._-]", "_").trim();
        if (base.isEmpty()) base = "document";
        if (base.length() > 100) base = base.substring(0, 100);
        return base + extension;
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
