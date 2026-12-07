package io.github.ivanbely.wallet.domain;

/** Result of an idempotent command: {@code replayed} is true when the stored result of an earlier identical request is returned. */
public record Idempotent<T>(T value, boolean replayed) {
}
