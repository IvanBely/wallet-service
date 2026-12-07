package io.github.ivanbely.wallet.domain;

public class SameWalletTransferException extends RuntimeException {

    public SameWalletTransferException() {
        super("Source and target wallets must differ");
    }
}
