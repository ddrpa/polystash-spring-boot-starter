package cc.ddrpa.dorian.polystash.springboot.autoconfigure;

import cc.ddrpa.dorian.polystash.core.blob.Blob;
import cc.ddrpa.dorian.polystash.core.blob.payload.MultipartFilePayload;
import cc.ddrpa.dorian.polystash.core.blobstore.BlobStore;
import cc.ddrpa.dorian.polystash.core.config.FullBlobStoreProperties;
import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import cc.ddrpa.dorian.polystash.provider.filesystem.FileSystemBlobStoreBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class MultipartFilePayloadTest {

    @TempDir
    Path tempDir;

    @Test
    void putBlobWithMultipartFilePayload() throws GeneralPolyStashException, IOException {
        Path image = Path.of("Awa-Subaru.png");
        if (!Files.exists(image)) {
            image = Path.of("../Awa-Subaru.png");
        }
        byte[] content = Files.readAllBytes(image);
        MockMultipartFile multipartFile = new MockMultipartFile(
                "file",
                "Awa-Subaru.png",
                "image/png",
                content);

        BlobStore blobStore = new FileSystemBlobStoreBuilder()
                .name("test")
                .properties(new FullBlobStoreProperties("fs").setBaseDir(tempDir.toString()))
                .build();

        Blob blob = blobStore.put("avatar",
                multipartFile.getOriginalFilename(),
                new MultipartFilePayload(multipartFile),
                Collections.emptyMap(),
                multipartFile.getContentType());

        Blob fetched = blobStore.stat(blob.getObjectName());
        assertNotNull(fetched);
        assertEquals("Awa-Subaru.png", fetched.getReadableName());
        assertEquals("image/png", fetched.getContentType());
    }
}
