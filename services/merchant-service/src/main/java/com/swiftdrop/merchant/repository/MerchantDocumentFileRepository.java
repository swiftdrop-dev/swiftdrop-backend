package com.swiftdrop.merchant.repository;

import com.swiftdrop.merchant.entity.MerchantDocumentFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface MerchantDocumentFileRepository extends JpaRepository<MerchantDocumentFile, UUID> {
}
