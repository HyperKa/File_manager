package org.example.file_manager_cloudflare.file.api;

import org.example.file_manager_cloudflare.common.exception.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.time.Instant;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // ========== ЯВНЫЕ ОБРАБОТЧИКИ (только доменные) ==========

    @ExceptionHandler(FileNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleNotFound(FileNotFoundException ex) {
        return buildResponse(HttpStatus.NOT_FOUND, "Not Found", ex.getMessage());
    }

    @ExceptionHandler(InvalidFileNameException.class)
    public ResponseEntity<ErrorResponse> handleInvalidName(InvalidFileNameException ex) {
        return buildResponse(HttpStatus.BAD_REQUEST, "Bad Request", ex.getMessage());
    }

    @ExceptionHandler(FileStorageException.class)
    public ResponseEntity<ErrorResponse> handleStorage(FileStorageException ex) {
        log.error("<GlobalExceptionHandler>: Storage error", ex);
        return buildResponse(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error",
                "Storage service unavailable");
    }

    // ========== УМНЫЙ FALLBACK (все остальные Spring исключения) ==========

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleAny(Exception ex) {
        // Определяем статус по типу исключения
        HttpStatus status = resolveStatus(ex);

        if (status.is5xxServerError()) {
            log.error("<GlobalExceptionHandler>: Server error", ex);
        } else {
            log.warn("<GlobalExceptionHandler>: Client error: {}", ex.getMessage());
        }

        // Сообщение для клиента (НЕ раскрываем внутренние детали для 5xx)
        String message = status.is5xxServerError()
                ? "An unexpected error occurred"
                : extractUserMessage(ex);

        return buildResponse(status, status.getReasonPhrase(), message);
    }

    // ========== ВСПОМОГАТЕЛЬНЫЕ МЕТОДЫ ==========

    private HttpStatus resolveStatus(Exception ex) {
        // Spring Web исключения (Bad Request)
        if (ex instanceof MissingServletRequestPartException ||
                ex instanceof MaxUploadSizeExceededException ||
                ex instanceof HttpMessageNotReadableException ||
                ex instanceof MethodArgumentNotValidException ||
                ex instanceof IllegalArgumentException) {
            return HttpStatus.BAD_REQUEST;
        }

        // Проблемы с данными
        if (ex instanceof OptimisticLockingFailureException) {
            return HttpStatus.CONFLICT;  // 409 - версия изменилась
        }

        // БД/транзакции — серверная ошибка
        if (ex instanceof DataAccessException ||
                ex instanceof TransactionException) {
            return HttpStatus.INTERNAL_SERVER_ERROR;
        }

        // Fallback
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    private String extractUserMessage(Exception ex) {
        // Для стандартных Spring исключений — берём их сообщение
        if (ex instanceof MissingServletRequestPartException e) {
            return "Required file part '" + e.getRequestPartName() + "' is missing";
        }
        if (ex instanceof MaxUploadSizeExceededException) {
            return "File size exceeds the maximum allowed limit";
        }
        if (ex instanceof HttpMessageNotReadableException) {
            return "Malformed JSON request";
        }
        if (ex instanceof MethodArgumentNotValidException e) {
            return e.getBindingResult().getFieldErrors().stream()
                    .map(err -> err.getField() + ": " + err.getDefaultMessage())
                    .reduce((a, b) -> a + "; " + b)
                    .orElse("Validation failed");
        }
        return ex.getMessage();
    }

    private ResponseEntity<ErrorResponse> buildResponse(HttpStatus status, String error, String message) {
        return ResponseEntity.status(status)
                .body(ErrorResponse.of(status.value(), error, message));
    }
}