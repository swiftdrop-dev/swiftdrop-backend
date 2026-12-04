package com.swiftdrop.parcel.storage;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;

import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Amazon S3-backed delivery photo storage. Objects are private (the bucket blocks public access),
 * encrypted with the bucket's KMS key, and keyed {@code pod/<asset id>} by an opaque UUID, so a key
 * reveals nothing about the parcel. Credentials come from the default provider chain (EKS Pod
 * Identity in the cluster).
 */
public class S3DeliveryPhotoStorage implements DeliveryPhotoStorage {
    static final String KEY_PREFIX = "pod/";
    private static final String RESOURCE_TYPE = "image";
    private static final Pattern ASSET_ID = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private final String bucket;
    private final Supplier<S3Client> clientProvider;

    public S3DeliveryPhotoStorage(String bucket, Supplier<S3Client> clientProvider) {
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("S3 bucket is required");
        }
        this.bucket = bucket;
        this.clientProvider = clientProvider;
    }

    @Override
    public StoredDeliveryPhoto upload(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            throw new IllegalArgumentException("Image bytes are required");
        }
        String format = detectFormat(imageBytes);
        String assetId = UUID.randomUUID().toString();
        String key = KEY_PREFIX + assetId;
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType("jpg".equals(format) ? "image/jpeg" : "image/png")
                .contentLength((long) imageBytes.length)
                .serverSideEncryption(ServerSideEncryption.AWS_KMS)
                .ifNoneMatch("*") // never overwrite an existing proof
                .build();
        try {
            clientProvider.get().putObject(request, RequestBody.fromBytes(imageBytes));
        } catch (RuntimeException providerFailure) {
            // Do not retain provider exceptions: they can carry request details.
            throw new S3StorageException("S3 image upload failed");
        }
        return new StoredDeliveryPhoto(assetId, key, format, imageBytes.length, RESOURCE_TYPE);
    }

    @Override
    public void deleteByAssetId(String assetId) {
        if (assetId == null || !ASSET_ID.matcher(assetId).matches()) {
            throw new IllegalArgumentException("Asset identifier is required");
        }
        try {
            clientProvider.get().deleteObject(DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(KEY_PREFIX + assetId)
                    .build());
        } catch (NoSuchKeyException alreadyGone) {
            // Repeated deletion is safe.
        } catch (RuntimeException providerFailure) {
            throw new S3StorageException("S3 asset deletion failed");
        }
    }

    /** The same signatures the validator accepts; formats use provider naming (jpg, png). */
    private static String detectFormat(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) {
            return "jpg";
        }
        if (bytes.length >= 8 && (bytes[0] & 0xff) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G') {
            return "png";
        }
        throw new IllegalArgumentException("Only JPEG and PNG images can be stored");
    }
}
