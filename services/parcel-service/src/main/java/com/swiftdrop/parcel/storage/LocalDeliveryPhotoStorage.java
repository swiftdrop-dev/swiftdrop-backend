package com.swiftdrop.parcel.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/**
 * Local filesystem fallback for Proof of Delivery photos when Cloudinary is not configured.
 * Stores real image bytes under a managed directory using opaque UUID filenames and never
 * exposes server filesystem paths in returned metadata.
 */
public class LocalDeliveryPhotoStorage implements DeliveryPhotoStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalDeliveryPhotoStorage.class);
    private static final String RESOURCE_TYPE = "image";

    private final Path storageDirectory;

    public LocalDeliveryPhotoStorage(Path storageDirectory) {
        if (storageDirectory == null) {
            throw new IllegalArgumentException("Local storage directory is required");
        }
        this.storageDirectory = storageDirectory.toAbsolutePath().normalize();
    }

    @Override
    public StoredDeliveryPhoto upload(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            throw new IllegalArgumentException("Image bytes are required");
        }
        String format = detectFormat(imageBytes);
        String id = UUID.randomUUID().toString();
        try {
            Files.createDirectories(storageDirectory);
            Path target = resolveSafePath(id, format);
            Files.write(target, imageBytes);
            log.info("Stored delivery photo proof locally [assetId={}, format={}, bytes={}]",
                    id, format, imageBytes.length);
            return new StoredDeliveryPhoto(id, "local/" + id, format, imageBytes.length, RESOURCE_TYPE);
        } catch (IOException ex) {
            throw new CloudinaryStorageException("Failed to store delivery photo locally");
        }
    }

    @Override
    public void deleteByAssetId(String assetId) {
        UUID parsedId = parseUuidOrThrow(assetId);
        String id = parsedId.toString();
        for (String ext : new String[]{"jpg", "png"}) {
            Path candidate = resolveSafePath(id, ext);
            try {
                Files.deleteIfExists(candidate);
            } catch (IOException ex) {
                throw new CloudinaryStorageException("Failed to delete local delivery photo");
            }
        }
    }

    @Override
    public Optional<byte[]> readByAssetId(String assetId) {
        UUID parsedId = parseUuidOrThrow(assetId);
        String id = parsedId.toString();
        for (String ext : new String[]{"jpg", "png"}) {
            Path candidate = resolveSafePath(id, ext);
            if (Files.isRegularFile(candidate)) {
                try {
                    return Optional.of(Files.readAllBytes(candidate));
                } catch (IOException ex) {
                    throw new CloudinaryStorageException("Failed to read local delivery photo");
                }
            }
        }
        return Optional.empty();
    }

    private String detectFormat(byte[] imageBytes) {
        if (imageBytes.length >= 3
                && (imageBytes[0] & 0xff) == 0xff
                && (imageBytes[1] & 0xff) == 0xd8
                && (imageBytes[2] & 0xff) == 0xff) {
            return "jpg";
        }
        if (imageBytes.length >= 8
                && (imageBytes[0] & 0xff) == 0x89
                && imageBytes[1] == 0x50
                && imageBytes[2] == 0x4E
                && imageBytes[3] == 0x47) {
            return "png";
        }
        throw new IllegalArgumentException("Unsupported image format: only JPEG and PNG are allowed");
    }

    private UUID parseUuidOrThrow(String assetId) {
        if (assetId == null || assetId.isBlank()) {
            throw new IllegalArgumentException("Asset identifier is required");
        }
        try {
            return UUID.fromString(assetId.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid asset identifier");
        }
    }

    private Path resolveSafePath(String uuid, String ext) {
        Path resolved = storageDirectory.resolve(uuid + "." + ext).normalize();
        if (!resolved.startsWith(storageDirectory)) {
            throw new IllegalArgumentException("Invalid storage path");
        }
        return resolved;
    }
}
