package com.swiftdrop.parcel.storage;

import java.util.Optional;

/** Storage boundary for delivery photo bytes. Provider configuration stays behind this interface. */
public interface DeliveryPhotoStorage {

    StoredDeliveryPhoto upload(byte[] imageBytes);

    /** Deletes by immutable provider asset identifier. Repeated deletion is safe. */
    void deleteByAssetId(String assetId);

    /** Reads raw image bytes when backed by local/direct storage. */
    default Optional<byte[]> readByAssetId(String assetId) {
        return Optional.empty();
    }
}
