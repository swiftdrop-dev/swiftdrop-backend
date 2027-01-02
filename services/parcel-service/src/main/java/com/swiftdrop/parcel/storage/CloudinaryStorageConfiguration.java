package com.swiftdrop.parcel.storage;

import com.cloudinary.Cloudinary;
import software.amazon.awssdk.services.s3.S3Client;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.function.Supplier;
import java.util.UUID;

@Configuration
@EnableConfigurationProperties(CloudinaryStorageProperties.class)
public class CloudinaryStorageConfiguration {

    @Bean
    public Supplier<Cloudinary> cloudinaryClientProvider(CloudinaryStorageProperties properties) {
        return new CloudinaryClientProvider(properties);
    }

    /**
     * Provider selection: Amazon S3 when {@code swiftdrop.storage.s3.bucket} is set (AWS
     * deployment), otherwise Cloudinary when it is configured, otherwise a local no-op store for
     * development that keeps only metadata.
     */
    @Bean
    public DeliveryPhotoStorage deliveryPhotoStorage(CloudinaryStorageProperties properties,
                                                       Supplier<Cloudinary> cloudinaryClientProvider,
                                                       @Value("${swiftdrop.storage.s3.bucket:}") String s3Bucket) {
        if (s3Bucket != null && !s3Bucket.isBlank()) {
            return new S3DeliveryPhotoStorage(s3Bucket, new LazyS3ClientProvider());
        }
        if (properties.getCloudName() == null || properties.getCloudName().isBlank()) {
            return new DeliveryPhotoStorage() {
                @Override
                public StoredDeliveryPhoto upload(byte[] imageBytes) {
                    String id = UUID.randomUUID().toString();
                    String format = (imageBytes != null && imageBytes.length >= 3 && (imageBytes[0] & 0xff) == 0xff && (imageBytes[1] & 0xff) == 0xd8) ? "jpg" : "png";
                    return new StoredDeliveryPhoto(id, "local/" + id, format, imageBytes != null ? imageBytes.length : 0L, "image");
                }

                @Override
                public void deleteByAssetId(String assetId) {
                }
            };
        }
        return new CloudinaryDeliveryPhotoStorage(properties, cloudinaryClientProvider);
    }

    /** Creates the S3 client on first use, so startup never needs AWS credentials. */
    static final class LazyS3ClientProvider implements Supplier<S3Client> {
        private volatile S3Client client;

        @Override
        public S3Client get() {
            S3Client current = client;
            if (current == null) {
                synchronized (this) {
                    current = client;
                    if (current == null) {
                        current = S3Client.create(); // region and credentials from the environment
                        client = current;
                    }
                }
            }
            return current;
        }
    }
}
