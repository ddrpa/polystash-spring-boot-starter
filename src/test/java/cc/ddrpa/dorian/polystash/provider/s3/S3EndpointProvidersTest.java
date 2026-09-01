package cc.ddrpa.dorian.polystash.provider.s3;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.endpoints.Endpoint;
import software.amazon.awssdk.services.s3.endpoints.S3EndpointParams;

import java.net.URI;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class S3EndpointProvidersTest {

    @Test
    void contextPathProviderBuildsPathStyleBucketUrl() throws Exception {
        URI endpoint = URI.create("https://example.net/context-path");
        var provider = S3EndpointProviders.contextPathProvider(endpoint, true);
        Endpoint resolved = provider.resolveEndpoint(S3EndpointParams.builder()
                .bucket("my-bucket")
                .build()).join();

        assertEquals("https://example.net/context-path/my-bucket", resolved.url().toString());
    }

    @Test
    void contextPathProviderWithoutBucketUsesContextPathOnly() throws Exception {
        URI endpoint = URI.create("https://example.net/context-path/");
        var provider = S3EndpointProviders.contextPathProvider(endpoint, true);
        Endpoint resolved = provider.resolveEndpoint(S3EndpointParams.builder().build()).join();

        assertEquals("https://example.net/context-path", resolved.url().toString());
    }

    @Test
    void builderDefaultsPathStyleWhenEndpointHasContextPath() {
        S3BlobStoreBuilder builder = new S3BlobStoreBuilder();
        assertTrue(builder.resolvePathStyleAccessForTest("https://example.net/context-path"));
    }

    @Test
    void rewritePresignedUrlInsertsContextPath() {
        String rewritten = S3EndpointProviders.rewritePresignedUrl(
                URI.create("https://example.net/context-path"),
                "https://example.net/my-bucket/object?X-Amz-Signature=abc");
        assertEquals("https://example.net/context-path/my-bucket/object?X-Amz-Signature=abc", rewritten);
    }

    @Test
    void builderRespectsExplicitPathStyleOverride() {
        S3BlobStoreBuilder builder = new S3BlobStoreBuilder().pathStyleAccess(false);
        assertEquals(false, builder.resolvePathStyleAccess(URI.create("https://example.net/context-path")));
    }

    @Test
    void hasContextPathDetectsNonRootPath() {
        assertTrue(S3EndpointProviders.hasContextPath(URI.create("https://example.net/context-path")));
        assertFalse(S3EndpointProviders.hasContextPath(URI.create("https://example.net/")));
        assertFalse(S3EndpointProviders.hasContextPath(URI.create("https://example.net")));
    }
}
