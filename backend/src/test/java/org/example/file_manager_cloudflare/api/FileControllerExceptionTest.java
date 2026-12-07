package org.example.file_manager_cloudflare.api;

import org.example.file_manager_cloudflare.common.exception.FileNotFoundException;
import org.example.file_manager_cloudflare.common.exception.InvalidFileNameException;
import org.example.file_manager_cloudflare.file.api.FileController;
import org.example.file_manager_cloudflare.file.api.GlobalExceptionHandler;
import org.example.file_manager_cloudflare.file.application.*;
import org.example.file_manager_cloudflare.file.domain.*;
import org.example.file_manager_cloudflare.file.domain.port.FileStoragePort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(FileController.class)
@Import(GlobalExceptionHandler.class)
class FileControllerExceptionTest {

    @Autowired private MockMvc mockMvc;

    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private RenameFileUseCase renameFileUseCase;
    @MockitoBean private DeleteFileUseCase deleteFileUseCase;
    @MockitoBean private DownloadFileUseCase downloadFileUseCase;
    @MockitoBean private GetAllFilesUseCase getAllFilesUseCase;
    @MockitoBean private UploadFileUseCase uploadFileUseCase;

    @MockitoBean
    private FileStoragePort fileStoragePort;


    /*
    возможны три сценария:
    1) Удаление несуществующего файла, тогда в ответе JSON с        404 Not found
    2) Переименование файла с пустым именем - тогда в ответе JSON с 400 Bad Request
    3) Успешное мягкое удаление
     */
    @Test
    @DisplayName("BE-5: DELETE несуществующего → 404 JSON без стектрейса")
    void shouldReturn404JsonOnDelete() throws Exception {
        UUID missingId = UUID.randomUUID();

        String expectedMessage = "File with id '" + missingId + "' not found";
        doThrow(new FileNotFoundException(expectedMessage))
                .when(deleteFileUseCase)
                .execute(any(FileId.class));

        mockMvc.perform(delete("/api/v1/files/" + missingId))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value("File with id '" + missingId + "' not found"))
                .andExpect(jsonPath("$.timestamp").exists())
                // Важно: стектрейса в ответе нет
                .andExpect(jsonPath("$.stackTrace").doesNotExist())
                .andExpect(jsonPath("$.trace").doesNotExist());
    }

    @Test
    @DisplayName("BE-5: PATCH с пустым именем → 400 JSON")
    void shouldReturn400JsonOnInvalidRename() throws Exception {
        UUID id = UUID.randomUUID();
        when(renameFileUseCase.execute(any(), any()))
                .thenThrow(new InvalidFileNameException("File name cannot be empty"));

        mockMvc.perform(patch("/api/v1/files/" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newName\": \"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"));
    }

    @Test
    @DisplayName("BE-5: Успешный DELETE → 204 (void метод работает без ошибок)")
    void shouldReturn204OnSuccessfulDelete() throws Exception {
        UUID fileId = UUID.randomUUID();

        doNothing()
                .when(deleteFileUseCase)
                .execute(any(FileId.class));

        mockMvc.perform(delete("/api/v1/files/" + fileId))
                .andExpect(status().isNoContent());  // isNoContent (204)
    }
}