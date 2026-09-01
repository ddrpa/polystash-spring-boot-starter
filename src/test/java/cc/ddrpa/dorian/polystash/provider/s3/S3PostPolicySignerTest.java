package cc.ddrpa.dorian.polystash.provider.s3;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class S3PostPolicySignerTest {

    @Test
    void signProducesRequiredPostFields() {
        Map<String, String> form = S3PostPolicySigner.sign(
                "my-bucket",
                "uploads/file.txt",
                "AKIATEST",
                "SECRETTEST",
                "us-east-1",
                Instant.parse("2030-01-01T00:00:00Z"),
                "text/",
                1024L,
                2048L);

        assertEquals("uploads/file.txt", form.get("key"));
        assertNotNull(form.get("policy"));
        assertEquals("AWS4-HMAC-SHA256", form.get("x-amz-algorithm"));
        assertTrue(form.get("x-amz-credential").contains("AKIATEST"));
        assertNotNull(form.get("x-amz-date"));
        assertNotNull(form.get("x-amz-signature"));
    }
}
