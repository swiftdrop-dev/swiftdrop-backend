package com.swiftdrop.parcel.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class LocalDeliveryPhotoStorageTest {

    @TempDir
    Path tempDir;

    private static final byte[] JPEG_SAMPLE = new byte[]{
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46
    };

    private static final byte[] PNG_SAMPLE = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00
    };

    @Test
    void uploadAndRead_persistsRealJpegBytesWithoutExposingFilesystemPath() {
        LocalDeliveryPhotoStorage storage = new LocalDeliveryPhotoStorage(tempDir);

        StoredDeliveryPhoto stored = storage.upload(JPEG_SAMPLE);

        assertNotNull(stored.assetId());
        assertEquals("jpg", stored.format());
        assertEquals(JPEG_SAMPLE.length, stored.byteSize());
        assertEquals("image", stored.resourceType());
        assertEquals("local/" + stored.assetId(), stored.publicId());
        assertFalse(stored.publicId().contains(tempDir.toString()));

        Optional<byte[]> readBack = storage.readByAssetId(stored.assetId());
        assertTrue(readBack.isPresent());
        assertArrayEquals(JPEG_SAMPLE, readBack.get());
    }

    @Test
    void uploadAndDelete_persistsPngAndRemovesFileSafely() {
        LocalDeliveryPhotoStorage storage = new LocalDeliveryPhotoStorage(tempDir);

        StoredDeliveryPhoto stored = storage.upload(PNG_SAMPLE);
        assertEquals("png", stored.format());
        assertTrue(storage.readByAssetId(stored.assetId()).isPresent());

        storage.deleteByAssetId(stored.assetId());
        assertTrue(storage.readByAssetId(stored.assetId()).isEmpty());
    }

    @Test
    void upload_rejectsUnsupportedFormat() {
        LocalDeliveryPhotoStorage storage = new LocalDeliveryPhotoStorage(tempDir);
        assertThrows(IllegalArgumentException.class, () -> storage.upload("not-an-image".getBytes()));
    }

    @Test
    void readAndDelete_rejectPathTraversalIdentifiers() {
        LocalDeliveryPhotoStorage storage = new LocalDeliveryPhotoStorage(tempDir);
        assertThrows(IllegalArgumentException.class, () -> storage.readByAssetId("../secret"));
        assertThrows(IllegalArgumentException.class, () -> storage.deleteByAssetId("../../etc/passwd"));
    }

    @Test
    void configuration_selectsLocalWhenCloudinaryUnconfigured_andCloudinaryWhenConfigured() {
        CloudinaryStorageConfiguration config = new CloudinaryStorageConfiguration();

        CloudinaryStorageProperties emptyProps = new CloudinaryStorageProperties();
        DeliveryPhotoStorage localBean = config.deliveryPhotoStorage(
                emptyProps, () -> null, tempDir.toString());
        assertInstanceOf(LocalDeliveryPhotoStorage.class, localBean);

        CloudinaryStorageProperties configuredProps = new CloudinaryStorageProperties();
        configuredProps.setCloudName("demo-cloud");
        configuredProps.setApiKey("demo-key");
        configuredProps.setApiSecret("demo-secret");
        DeliveryPhotoStorage cloudBean = config.deliveryPhotoStorage(
                configuredProps, () -> null, tempDir.toString());
        assertInstanceOf(CloudinaryDeliveryPhotoStorage.class, cloudBean);
    }
}
