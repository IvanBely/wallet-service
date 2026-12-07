package io.github.ivanbely.wallet.api;

import java.util.List;

/** {@code nextCursor} is null on the last page. */
public record OperationPage(List<OperationResponse> items, String nextCursor) {
}
