package org.example.file_manager_cloudflare.application;

import org.example.file_manager_cloudflare.common.exception.FileNotFoundException;
import org.example.file_manager_cloudflare.file.application.DeleteFileUseCase;
import org.example.file_manager_cloudflare.file.domain.*;
import org.example.file_manager_cloudflare.file.domain.port.FileMetadataRepository;
import org.example.file_manager_cloudflare.file.domain.port.FileStoragePort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeleteFileUseCaseTest {

    @Mock
    private FileMetadataRepository metadataRepository;

    @Mock
    private FileStoragePort storagePort;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private TransactionStatus transactionStatus;

    private DeleteFileUseCase deleteFileUseCase;

    private final UserId testUserId = UserId.createFromUUID(
            UUID.fromString("00000000-0000-0000-0000-000000000001")
    );

    @BeforeEach
    public void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenReturn(transactionStatus);

        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        deleteFileUseCase = new DeleteFileUseCase(metadataRepository, storagePort, transactionTemplate);
    }

    @Test
    @DisplayName("BE-4: Soft delete — файл помечается удалённым, но НЕ удаляется из S3")
    void execute_WhenFileExists_ShouldSoftDeleteWithoutDeletingFromS3() {
        FileId fileId = new FileId(UUID.randomUUID());
        byte[] fileContent = "test content".getBytes();

        FileMetadata metadata = FileMetadata.pending(
                testUserId,
                new FileName("test.pdf"),
                new StorageKey("files/" + fileId.value()),
                new FileMediaType("application/pdf"),
                fileContent.length
        );

        when(metadataRepository.findFileById(eq(fileId))).thenReturn(Optional.of(metadata));

        assertDoesNotThrow(() -> deleteFileUseCase.execute(fileId));

        // Файл помечен как удалённый в БД
        verify(metadataRepository, times(1)).markAsDeleted(eq(fileId));

        // НО НЕ удалён из S3 (это и есть soft delete!)
        verify(storagePort, never()).deleteFile(any());
    }

    @Test
    @DisplayName("BE-4: DELETE несуществующего файла выбрасывает FileNotFoundException")
    void execute_WhenFileNotFound_ShouldThrowFileNotFoundException() {
        // Arrange
        FileId fileId = new FileId(UUID.randomUUID());
        when(metadataRepository.findFileById(eq(fileId))).thenReturn(Optional.empty());

        assertThrows(FileNotFoundException.class, () -> {
            deleteFileUseCase.execute(fileId);
        });

        // Ни БД, ни S3 не тронуты
        verify(storagePort, never()).deleteFile(any());
        verify(metadataRepository, never()).markAsDeleted(any());
    }

    @Test
    @DisplayName("BE-4: Повторный DELETE уже удалённого файла выбрасывает FileNotFoundException")
    void execute_WhenFileAlreadyDeleted_ShouldThrowFileNotFoundException() {
        // findById возвращает empty (фильтр deletedAt IS NULL)
        FileId fileId = new FileId(UUID.randomUUID());
        when(metadataRepository.findFileById(eq(fileId))).thenReturn(Optional.empty());

        assertThrows(FileNotFoundException.class, () -> {
            deleteFileUseCase.execute(fileId);
        });

        // markAsDeleted не вызывается повторно
        verify(metadataRepository, never()).markAsDeleted(any());
    }
}