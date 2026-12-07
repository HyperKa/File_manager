package org.example.file_manager_cloudflare.file.infrastructure.scheduler;

import org.example.file_manager_cloudflare.file.domain.port.FileMetadataRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

@Component
public class FailedFilesCleanupJob {

    private final FileMetadataRepository metadataRepo;
    private static final Logger log = LoggerFactory.getLogger(FailedFilesCleanupJob.class);

    public FailedFilesCleanupJob(FileMetadataRepository metadataRepo) {
        this.metadataRepo = metadataRepo;
    }

    /**
     * Фоновая задача очистки FAILED-записей старше 4 часов.
     * Запускается автоматически раз в час.
     */
    @Scheduled(fixedRate = 3_600_000)  // 1 час в миллисекундах
    @Transactional
    public void cleanupFailedFiles() {
        Instant cutoff = Instant.now().minus(Duration.ofHours(4));
        int deleted = metadataRepo.deleteFailedFilesOlderThan(cutoff);
        if (deleted > 0) {
            log.info("<CleanupJob>: Deleted {} failed files older than {}", deleted, cutoff);
        }
    }
}
