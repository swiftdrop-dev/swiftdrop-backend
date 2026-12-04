package com.swiftdrop.parcel.storage;

/** S3 storage failure with a fixed, credential-free message. */
public class S3StorageException extends RuntimeException {
    public S3StorageException(String message) {
        super(message);
    }
}
