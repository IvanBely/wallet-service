package io.github.ivanbely.wallet.api;

import io.github.ivanbely.wallet.domain.CaptureExceedsHoldException;
import io.github.ivanbely.wallet.domain.DailyLimitExceededException;
import io.github.ivanbely.wallet.domain.HoldNotActiveException;
import io.github.ivanbely.wallet.domain.HoldNotFoundException;
import io.github.ivanbely.wallet.domain.IdempotencyKeyReusedException;
import io.github.ivanbely.wallet.domain.InsufficientFundsException;
import io.github.ivanbely.wallet.domain.SameWalletTransferException;
import io.github.ivanbely.wallet.domain.WalletNotFoundException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.LinkedHashMap;
import java.util.Map;

/** All errors are returned as RFC 9457 problem details with a stable machine-readable {@code code}. */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(WalletNotFoundException.class)
    ProblemDetail walletNotFound(WalletNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "wallet-not-found", e.getMessage());
    }

    @ExceptionHandler(InsufficientFundsException.class)
    ProblemDetail insufficientFunds(InsufficientFundsException e) {
        return problem(HttpStatus.CONFLICT, "insufficient-funds", e.getMessage());
    }

    @ExceptionHandler(DailyLimitExceededException.class)
    ProblemDetail dailyLimitExceeded(DailyLimitExceededException e) {
        return problem(HttpStatus.CONFLICT, "daily-limit-exceeded", e.getMessage());
    }

    @ExceptionHandler(HoldNotFoundException.class)
    ProblemDetail holdNotFound(HoldNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "hold-not-found", e.getMessage());
    }

    @ExceptionHandler(HoldNotActiveException.class)
    ProblemDetail holdNotActive(HoldNotActiveException e) {
        return problem(HttpStatus.CONFLICT, "hold-not-active", e.getMessage());
    }

    @ExceptionHandler(CaptureExceedsHoldException.class)
    ProblemDetail captureExceedsHold(CaptureExceedsHoldException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "capture-exceeds-hold", e.getMessage());
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail idempotencyKeyReused(IdempotencyKeyReusedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reused", e.getMessage());
    }

    @ExceptionHandler(SameWalletTransferException.class)
    ProblemDetail sameWallet(SameWalletTransferException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "same-wallet-transfer", e.getMessage());
    }

    @ExceptionHandler(Cursor.InvalidCursorException.class)
    ProblemDetail invalidCursor(Cursor.InvalidCursorException e) {
        return problem(HttpStatus.BAD_REQUEST, "invalid-cursor", e.getMessage());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError error : e.getBindingResult().getFieldErrors()) {
            errors.putIfAbsent(error.getField(), error.getDefaultMessage());
        }
        return validationFailed(errors);
    }

    /**
     * Raised instead of {@link MethodArgumentNotValidException} when a handler also has constraints on headers or
     * query parameters: Spring then validates the whole method at once.
     */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException e,
                                                                            HttpHeaders headers,
                                                                            HttpStatusCode status,
                                                                            WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (ParameterValidationResult result : e.getParameterValidationResults()) {
            if (result instanceof ParameterErrors parameterErrors) {
                for (FieldError error : parameterErrors.getFieldErrors()) {
                    errors.putIfAbsent(error.getField(), error.getDefaultMessage());
                }
            } else {
                String name = result.getMethodParameter().getParameterName();
                result.getResolvableErrors().stream().findFirst()
                        .ifPresent(error -> errors.putIfAbsent(name, error.getDefaultMessage()));
            }
        }
        return validationFailed(errors);
    }

    private static ResponseEntity<Object> validationFailed(Map<String, String> errors) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "validation-failed", "Request has invalid fields");
        problem.setProperty("errors", errors);
        return ResponseEntity.badRequest().body(problem);
    }

    static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return problem;
    }
}
