package com.swiftdrop.parcel.storage;

import com.cloudinary.Cloudinary;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.util.function.Supplier;

@Configuration
@EnableConfigurationProperties(CloudinaryStorageProperties.class)
public class CloudinaryStorageConfiguration {

    @Bean
    public Supplier<Cloudinary> cloudinaryClientProvider(CloudinaryStorageProperties properties) {
        return new CloudinaryClientProvider(properties);
    }

    @Bean
    public DeliveryPhotoStorage deliveryPhotoStorage(
            CloudinaryStorageProperties properties,
            Supplier<Cloudinary> cloudinaryClientProvider,
            @Value("${parcel.photo.local-dir:${java.io.tmpdir}/swiftdrop-pod-photos}") String localPhotoDir) {
        if (properties.getCloudName() == null || properties.getCloudName().isBlank()) {
            return new LocalDeliveryPhotoStorage(Path.of(localPhotoDir));
        }
        return new CloudinaryDeliveryPhotoStorage(properties, cloudinaryClientProvider);
    }
}
