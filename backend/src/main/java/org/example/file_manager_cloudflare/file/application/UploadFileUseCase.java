package org.example.file_manager_cloudflare.file.application;

import io.micrometer.common.util.internal.logging.Slf4JLoggerFactory;
import org.example.file_manager_cloudflare.common.exception.FileStorageException;
import org.example.file_manager_cloudflare.file.domain.*;
import org.example.file_manager_cloudflare.file.domain.port.FileMetadataRepository;
import org.example.file_manager_cloudflare.file.domain.port.FileStoragePort;
import org.example.file_manager_cloudflare.file.infrastructure.persistence.FileRecordEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

@Service
public class UploadFileUseCase {

    private static final Logger log = LoggerFactory.getLogger(UploadFileUseCase.class);
    private static final int MAX_RETRIES = 3;
    private static final long DEDUPLICATION_LIMIT_BYTES = 5 * 1024 * 1024; // 5 МБ

    private final FileMetadataRepository metadataRepo;
    private final FileStoragePort storagePort;
    private final TransactionTemplate transactionTemplate;

    public UploadFileUseCase(FileMetadataRepository metadataRepo, FileStoragePort storagePort, TransactionTemplate transactionTemplate) {
        this.metadataRepo = metadataRepo;
        this.storagePort = storagePort;
        this.transactionTemplate = transactionTemplate;
    }

    public FileMetadata uploadFile(UploadFileCommand command, UserId ownerId) {
        if (command.sizeBytes() == 0) {
            throw new IllegalArgumentException("<UploadFileUseCase>: File is empty");
        }

        // Чтение потока в память (безопасно, т.к. <= 5 МБ)
        byte[] fileBytes;
        try {
            fileBytes = command.content().readAllBytes();
        } catch (IOException e) {
            throw new FileStorageException("Failed to read file content", e);
        }

        // вычисление SHA-256:
        String sha256 = null;
        if (command.sizeBytes() <= DEDUPLICATION_LIMIT_BYTES) {
            sha256 = Sha256Calculator.calculate(new ByteArrayInputStream(fileBytes));
            log.info("<UploadFileUseCase>: Calculated SHA256: {}", sha256);
        }

        StorageKey finalStorageKey;
        String existingETag = null;
        FileId uniqueFileId;

        if (sha256 != null) {
            Optional<FileMetadata> existingFile = metadataRepo.findBySha256(sha256);
            if (existingFile.isPresent()) {
                FileMetadata duplicate = existingFile.get();
                finalStorageKey = duplicate.storageKey();
                existingETag = duplicate.eTag();
                uniqueFileId = FileId.generateNewRandomUUID();
                log.info("<UploadFileUseCase>: Deduplication hit! Reusing storageKey: {}", finalStorageKey.value());
            } else {
                // Новый файл — свой storageKey (с retry для FileId)
                uniqueFileId = getUniqueFileId();
                finalStorageKey = new StorageKey("files/" + uniqueFileId.value());
            }
        } else {
            // Файл > 5MB, без дедупликации
            uniqueFileId = getUniqueFileId();
            finalStorageKey = new StorageKey("files/" + uniqueFileId.value());
        }

        // создание записи
        FileName fileName = new FileName(command.fileName());
        FileMediaType mediaType = validateBrowserMediaType(command);

        FileMetadata pending = FileMetadata.pending(
                ownerId,
                fileName,
                finalStorageKey,
                mediaType,
                command.sizeBytes()
        );

        FileMetadata created = transactionTemplate.execute(status ->
                metadataRepo.createFile(pending)
        );

        // если это новый файл - взятие eTag оригинала
        String eTag;
        if (existingETag != null) {
            eTag = existingETag;
        }
        // иначе создание нового файла с возвратом eTag как пути сохранения
        else {
            try {
                StoreCommand storeCommand = new StoreCommand(finalStorageKey, mediaType, command.sizeBytes());
                StoredFile storedFile = storeFileWithRetry(fileBytes, storeCommand, 3);
                eTag = storedFile.eTag();
            } catch (Exception e) {
                handleUploadFailure(created, e);
                throw new FileStorageException("Failed to upload file to storage", e);
            }
        }

        created.markReady(eTag, sha256);
        transactionTemplate.executeWithoutResult(status -> metadataRepo.saveFile(created));

        return created;
    }

    private FileId getUniqueFileId() {
        FileId uniqueFileId = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            FileId candidateFileId = FileId.generateNewRandomUUID();
            if (metadataRepo.existsById(candidateFileId)) {
                log.warn("<UploadFileUseCase>: collision detected by id: {}.", candidateFileId.value());
                continue;
            }
            uniqueFileId = candidateFileId;
            log.info("<UploadFileUseCase>: Successfully generated unique FileId: {}", uniqueFileId.value());
            break;
        }

        if (uniqueFileId == null) {
            throw new RuntimeException("<UploadFileUseCase>: Failed to generate a unique FileId after " + MAX_RETRIES + " attempts.");
        }
        return uniqueFileId;
    }


    private void handleUploadFailure(FileMetadata metadata, Exception e) {
        log.error("<UploadFileUseCase>: S3 upload failed for FileId: {}", metadata.id().value(), e);
        transactionTemplate.executeWithoutResult(status -> {
            metadata.markFailed();
            metadataRepo.saveFile(metadata);
        });
        throw new RuntimeException("Ошибка при загрузке файла в S3", e);
    }

    private FileMediaType validateBrowserMediaType(UploadFileCommand command) {
        String mediaType = command.mediaType();
        if (mediaType != null && !mediaType.isEmpty() && !mediaType.equals("application/octet-stream")) {
            return new FileMediaType(mediaType);
        }

        String filename = command.fileName().toLowerCase();
        if (filename.endsWith(".docx")) return new FileMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        if (filename.endsWith(".doc")) return new FileMediaType("application/msword");
        if (filename.endsWith(".txt")) return new FileMediaType("text/plain");
        if (filename.endsWith(".pdf")) return new FileMediaType("application/pdf");

        throw new IllegalArgumentException("<UploadFileUseCase>: Неподдерживаемый тип файла от браузера: " + filename);
    }

    private StoredFile storeFileWithRetry(byte[] fileBytes, StoreCommand storeCommand, int maxRetries) {
        Exception lastException = null;

        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try {
                InputStream uploadStream = new ByteArrayInputStream(fileBytes);
                return storagePort.storeFile(uploadStream, storeCommand);
            } catch (Exception e) {
                lastException = e;
                log.warn("<UploadFileUseCase>: S3 upload attempt {}/{} failed: {}",
                        attempt, maxRetries, e.getMessage());

                if (attempt < maxRetries) {
                    try {
                        Thread.sleep((long) Math.pow(2, attempt) * 1000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new FileStorageException("Upload interrupted", ie);
                    }
                }
            }
        }

        throw new FileStorageException("Failed to upload file after " + maxRetries + " attempts", lastException);
    }
}