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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantDocumentFileServiceTest {

    static final byte[] PDF = "%PDF-1.7\n%test\n".getBytes();
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};

    @Mock MerchantRepository merchantRepository;
    @Mock MerchantDocumentRepository documentRepository;
    @Mock MerchantDocumentFileRepository fileRepository;

    MerchantDocumentFileService service;
    UUID merchantId = UUID.randomUUID();
    Merchant merchant;

    @BeforeEach
    void setUp() throws Exception {
        service = new MerchantDocumentFileService(merchantRepository, documentRepository, fileRepository, new MerchantMapper());
        merchant = new Merchant();
        setId(merchant, merchantId);
    }

    @Test
    void storesThePdfAndPointsTheDocumentAtItsDownloadPath() throws Exception {
        UUID docId = UUID.randomUUID();
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(documentRepository.save(any(MerchantDocument.class))).thenAnswer(i -> {
            MerchantDocument d = i.getArgument(0);
            setId(d, docId);
            return d;
        });

        MerchantDocumentResponse r = service.upload(merchantId, DocumentType.BUSINESS_REGISTRATION, "C:\\scans\\../Cert \"2026\".pdf", PDF);

        assertThat(r.getFileUrl()).isEqualTo("/api/v1/merchants/onboarding/" + merchantId + "/documents/" + docId + "/file");
        assertThat(r.getMimeType()).isEqualTo("application/pdf");
        assertThat(r.getFileName()).isEqualTo("Cert _2026_.pdf");
        ArgumentCaptor<MerchantDocumentFile> stored = ArgumentCaptor.forClass(MerchantDocumentFile.class);
        verify(fileRepository).save(stored.capture());
        assertThat(stored.getValue().getDocumentId()).isEqualTo(docId);
        assertThat(stored.getValue().getContent()).isEqualTo(PDF);
        assertThat(stored.getValue().getSha256()).hasSize(64);
    }

    @Test
    void theTypeComesFromTheBytesNotTheName() {
        assertThat(MerchantDocumentFileService.detectMimeType(PNG)).isEqualTo("image/png");
        assertThat(MerchantDocumentFileService.detectMimeType(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0})).isEqualTo("image/jpeg");
        assertThat(MerchantDocumentFileService.safeFileName("invoice.pdf", "image/png")).isEqualTo("invoice.png");
    }

    @Test
    void refusesFilesThatAreNotPdfJpegOrPng() {
        byte[] html = "<html><script>alert(1)</script>".getBytes();
        assertThatThrownBy(() -> service.upload(merchantId, DocumentType.BUSINESS_REGISTRATION, "cert.pdf", html))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Upload a PDF, JPEG or PNG file");
        verifyNoInteractions(documentRepository, fileRepository);
    }

    @Test
    void refusesEmptyAndOversizedFiles() {
        assertThatThrownBy(() -> service.upload(merchantId, DocumentType.TAX_CERTIFICATE, "a.pdf", new byte[0]))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("The document file is empty");
        byte[] big = Arrays.copyOf(PDF, (int) MerchantDocumentFileService.MAX_BYTES + 1);
        assertThatThrownBy(() -> service.upload(merchantId, DocumentType.TAX_CERTIFICATE, "a.pdf", big))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("The document is larger than 5 MB");
        verifyNoInteractions(documentRepository, fileRepository);
    }

    @Test
    void anotherMerchantsDocumentIsNotFound() throws Exception {
        UUID docId = UUID.randomUUID();
        Merchant other = new Merchant();
        setId(other, UUID.randomUUID());
        MerchantDocument doc = new MerchantDocument();
        doc.setMerchant(other);
        when(documentRepository.findById(docId)).thenReturn(Optional.of(doc));
        assertThatThrownBy(() -> service.download(merchantId, docId)).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(fileRepository);
    }

    static void setId(Object entity, UUID id) throws Exception {
        Field f = entity.getClass().getDeclaredField("id");
        f.setAccessible(true);
        f.set(entity, id);
    }
}
