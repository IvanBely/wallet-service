package io.github.ivanbely.wallet.dto.request;

import io.github.ivanbely.wallet.model.OperationType;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;
@Data
@AllArgsConstructor
@NoArgsConstructor
public class EditWalletRequest {
    private UUID id;
    private OperationType operationType;
    private double amount;

}
