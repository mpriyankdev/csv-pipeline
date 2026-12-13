package com.acmebank.csvconverter.s3;

import java.util.Objects;

/** A pointer to one S3 object: bucket + (already URL-decoded) key. */
public record S3ObjectRef(String bucket, String key) {

    public S3ObjectRef {
        Objects.requireNonNull(bucket, "bucket");
        Objects.requireNonNull(key, "key");
        if (bucket.isBlank() || key.isBlank()) {
            throw new IllegalArgumentException("bucket and key must not be blank");
        }
    }

    @Override
    public String toString() {
        return "s3://" + bucket + "/" + key;
    }
}
