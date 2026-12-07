package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.Operation;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.UUID;

/** Opaque page cursor: position of the last returned operation, so clients cannot depend on its format. */
record Cursor(OffsetDateTime createdAt, UUID id) {

    static Cursor after(Operation operation) {
        return new Cursor(operation.createdAt(), operation.id());
    }

    String encode() {
        String raw = createdAt + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static Cursor decode(String value) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
            int separator = raw.indexOf('|');
            return new Cursor(OffsetDateTime.parse(raw.substring(0, separator)),
                    UUID.fromString(raw.substring(separator + 1)));
        } catch (RuntimeException e) {
            throw new InvalidCursorException();
        }
    }

    static class InvalidCursorException extends RuntimeException {
        InvalidCursorException() {
            super("Malformed cursor");
        }
    }
}
