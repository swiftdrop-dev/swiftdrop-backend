package com.swiftdrop.parcel.storage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class S3DeliveryPhotoStorageTest {
    private static final byte[] JPEG = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, 1, 2, 3};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 9};

    private final S3Client s3 = mock(S3Client.class);
    private final S3DeliveryPhotoStorage storage = new S3DeliveryPhotoStorage("pod-bucket", () -> s3);

    @Test
    void uploadsPrivateEncryptedObjectUnderOpaqueKeyWithoutOverwriting() {
        StoredDeliveryPhoto stored = storage.upload(JPEG);

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3).putObject(request.capture(), any(RequestBody.class));
        PutObjectRequest put = request.getValue();
        assertThat(put.bucket()).isEqualTo("pod-bucket");
        assertThat(put.key()).isEqualTo("pod/" + stored.assetId());
        assertThat(put.serverSideEncryption()).isEqualTo(ServerSideEncryption.AWS_KMS);
        assertThat(put.ifNoneMatch()).isEqualTo("*");
        assertThat(put.contentType()).isEqualTo("image/jpeg");
        assertThat(put.contentLength()).isEqualTo(JPEG.length);

        assertThat(stored.assetId()).matches("[0-9a-f-]{36}");
        assertThat(stored.publicId()).isEqualTo(put.key());
        assertThat(stored.format()).isEqualTo("jpg");
        assertThat(stored.byteSize()).isEqualTo(JPEG.length);
        assertThat(stored.resourceType()).isEqualTo("image");
    }

    @Test
    void reportsPngInProviderNaming() {
        assertThat(storage.upload(PNG).format()).isEqualTo("png");
    }

    @Test
    void rejectsEmptyOrUnsupportedBytesBeforeCallingS3() {
        assertThatThrownBy(() -> storage.upload(new byte[0])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.upload(new byte[] {1, 2, 3, 4})).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(s3);
    }

    @Test
    void hidesProviderFailureDetails() {
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(S3Exception.builder().message("secret request details").build());

        assertThatThrownBy(() -> storage.upload(JPEG))
                .isInstanceOf(S3StorageException.class)
                .hasMessage("S3 image upload failed")
                .hasNoCause();
    }

    @Test
    void deletesByAssetIdAndToleratesMissingObjects() {
        String assetId = "123e4567-e89b-12d3-a456-426614174000";
        storage.deleteByAssetId(assetId);

        ArgumentCaptor<DeleteObjectRequest> request = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3).deleteObject(request.capture());
        assertThat(request.getValue().key()).isEqualTo("pod/" + assetId);

        when(s3.deleteObject(any(DeleteObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());
        storage.deleteByAssetId(assetId);
    }

    @Test
    void refusesAssetIdsThatAreNotUuids() {
        assertThatThrownBy(() -> storage.deleteByAssetId("../receipts/x")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(s3);
    }
}
