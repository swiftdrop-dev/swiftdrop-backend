package com.swiftdrop.parcel.storage;

import com.cloudinary.Cloudinary;
import com.cloudinary.api.exceptions.NotFound;
import com.cloudinary.utils.ObjectUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** Cloudinary-backed implementation with fixed resource type, access mode, and namespace. */
public class CloudinaryDeliveryPhotoStorage implements DeliveryPhotoStorage {
    private static final String FOLDER = "swiftdrop/parcel-delivery-proof";
    private static final String RESOURCE_TYPE = "image";
    private static final String DELIVERY_TYPE = "authenticated";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final CloudinaryStorageProperties properties;
    private final Supplier<Cloudinary> cloudinaryClientProvider;
    private final Function<String, Optional<byte[]>> urlDownloader;

    public CloudinaryDeliveryPhotoStorage(CloudinaryStorageProperties properties,
                                          Supplier<Cloudinary> cloudinaryClientProvider) {
        this(properties, cloudinaryClientProvider, CloudinaryDeliveryPhotoStorage::downloadFromSignedUrl);
    }

    CloudinaryDeliveryPhotoStorage(CloudinaryStorageProperties properties,
                                   Supplier<Cloudinary> cloudinaryClientProvider,
                                   Function<String, Optional<byte[]>> urlDownloader) {
        this.properties = properties;
        this.cloudinaryClientProvider = cloudinaryClientProvider;
        this.urlDownloader = urlDownloader;
    }

    @Override
    @SuppressWarnings("unchecked")
    public StoredDeliveryPhoto upload(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            throw new IllegalArgumentException("Image bytes are required");
        }
        properties.validateForOperation();
        String opaquePublicId = UUID.randomUUID().toString();
        Map<String, Object> options = ObjectUtils.asMap(
                "resource_type", RESOURCE_TYPE,
                "type", DELIVERY_TYPE,
                "folder", FOLDER,
                "public_id", opaquePublicId,
                "overwrite", false,
                "unique_filename", false,
                "use_filename", false);

        try {
            Cloudinary cloudinary = cloudinaryClientProvider.get();
            Map<String, Object> result = cloudinary.uploader().upload(imageBytes, options);
            return mapUploadResult(result);
        } catch (CloudinaryStorageException exception) {
            throw exception;
        } catch (Exception providerFailure) {
            // Do not retain provider exceptions: they can contain request details or credentials.
            throw new CloudinaryStorageException("Cloudinary image upload failed");
        }
    }

    @Override
    public void deleteByAssetId(String assetId) {
        if (assetId == null || assetId.isBlank()) {
            throw new IllegalArgumentException("Asset identifier is required");
        }
        properties.validateForOperation();
        try {
            Cloudinary cloudinary = cloudinaryClientProvider.get();
            Map<?, ?> result = cloudinary.api().deleteResourcesByAssetIds(
                    List.of(assetId), ObjectUtils.emptyMap());
            assertDeleteSucceeded(result, assetId);
        } catch (CloudinaryStorageException exception) {
            throw exception;
        } catch (Exception providerFailure) {
            // Do not retain provider exceptions: they can contain request details or credentials.
            throw new CloudinaryStorageException("Cloudinary asset deletion failed");
        }
    }

    @Override
    public Optional<byte[]> readByAssetId(String assetId) {
        if (assetId == null || assetId.isBlank()) {
            throw new IllegalArgumentException("Asset identifier is required");
        }
        properties.validateForOperation();
        try {
            Cloudinary cloudinary = cloudinaryClientProvider.get();
            Map<?, ?> resource = cloudinary.api().resourceByAssetID(assetId.trim(), ObjectUtils.emptyMap());
            if (resource == null) {
                throw new CloudinaryStorageException("Cloudinary asset retrieval failed");
            }
            Object publicIdObj = resource.get("public_id");
            Object formatObj = resource.get("format");
            Object resourceTypeObj = resource.get("resource_type");
            Object deliveryTypeObj = resource.get("type");
            if (!(publicIdObj instanceof String publicId) || publicId.isBlank()
                    || !publicId.startsWith(FOLDER + "/")
                    || !(formatObj instanceof String format) || format.isBlank()
                    || !RESOURCE_TYPE.equals(resourceTypeObj)
                    || !DELIVERY_TYPE.equals(deliveryTypeObj)) {
                throw new CloudinaryStorageException("Cloudinary asset retrieval failed");
            }
            String signedDownloadUrl = cloudinary.privateDownload(
                    publicId,
                    format,
                    ObjectUtils.asMap(
                            "resource_type", RESOURCE_TYPE,
                            "type", DELIVERY_TYPE));
            if (signedDownloadUrl == null || signedDownloadUrl.isBlank()) {
                throw new CloudinaryStorageException("Cloudinary asset retrieval failed");
            }
            Optional<byte[]> bytes = urlDownloader.apply(signedDownloadUrl);
            if (bytes == null) {
                return Optional.empty();
            }
            if (bytes.isPresent() && bytes.get().length == 0) {
                throw new CloudinaryStorageException("Cloudinary asset retrieval failed");
            }
            return bytes;
        } catch (NotFound notFound) {
            return Optional.empty();
        } catch (CloudinaryStorageException exception) {
            throw exception;
        } catch (Exception providerFailure) {
            // Do not retain provider exceptions: they can contain signed URLs or credentials.
            throw new CloudinaryStorageException("Cloudinary asset retrieval failed");
        }
    }

    private static Optional<byte[]> downloadFromSignedUrl(String signedDownloadUrl) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(CONNECT_TIMEOUT)
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(signedDownloadUrl))
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 404) {
                return Optional.empty();
            }
            if (response.statusCode() != 200 || response.body() == null || response.body().length == 0) {
                throw new CloudinaryStorageException("Cloudinary asset retrieval failed");
            }
            return Optional.of(response.body());
        } catch (CloudinaryStorageException exception) {
            throw exception;
        } catch (Exception networkFailure) {
            throw new CloudinaryStorageException("Cloudinary asset retrieval failed");
        }
    }

    private StoredDeliveryPhoto mapUploadResult(Map<String, Object> result) {
        if (result == null) {
            throw new CloudinaryStorageException("Cloudinary returned an invalid upload result");
        }
        Object assetId = result.get("asset_id");
        Object publicId = result.get("public_id");
        Object format = result.get("format");
        Object byteSize = result.get("bytes");
        Object resourceType = result.get("resource_type");
        if (!(assetId instanceof String assetIdValue) || assetIdValue.isBlank()
                || !(publicId instanceof String publicIdValue) || publicIdValue.isBlank()
                || !(format instanceof String formatValue) || formatValue.isBlank()
                || !(byteSize instanceof Number byteSizeValue) || byteSizeValue.longValue() < 0
                || !RESOURCE_TYPE.equals(resourceType)) {
            throw new CloudinaryStorageException("Cloudinary returned an invalid upload result");
        }
        return new StoredDeliveryPhoto(assetIdValue, publicIdValue, formatValue,
                byteSizeValue.longValue(), RESOURCE_TYPE);
    }

    private void assertDeleteSucceeded(Map<?, ?> result, String assetId) {
        if (result == null) {
            throw new CloudinaryStorageException("Cloudinary returned an invalid deletion result");
        }
        Object deleted = result.get("deleted");
        if (deleted instanceof Map<?, ?> deletedAssets) {
            Object state = deletedAssets.get(assetId);
            if ("deleted".equals(state) || "not_found".equals(state)) {
                return;
            }
        }
        throw new CloudinaryStorageException("Cloudinary did not confirm asset deletion");
    }
}
