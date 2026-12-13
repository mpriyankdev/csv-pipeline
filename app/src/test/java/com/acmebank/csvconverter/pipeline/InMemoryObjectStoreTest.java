package com.acmebank.csvconverter.pipeline;

import com.acmebank.csvconverter.s3.S3ObjectRef;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** The fake used by lifecycle tests satisfies the ObjectStore contract. */
class InMemoryObjectStoreTest extends ObjectStoreContract {

    private final InMemoryObjectStore memory = new InMemoryObjectStore();

    @Override
    protected ObjectStore createStore() {
        return memory;
    }

    @Override
    protected String bucket() {
        return "mem";
    }

    @Override
    protected String rawPut(S3ObjectRef ref, String content) {
        return memory.put(ref, content.getBytes(StandardCharsets.UTF_8), "text/csv");
    }

    @Override
    protected Optional<String> rawRead(S3ObjectRef ref) {
        return memory.read(ref).map(b -> new String(b, StandardCharsets.UTF_8));
    }

    @Override
    protected Optional<String> rawContentType(S3ObjectRef ref) {
        return memory.contentType(ref);
    }

    @Override
    protected void rawDelete(S3ObjectRef ref) {
        memory.delete(ref);
    }
}
