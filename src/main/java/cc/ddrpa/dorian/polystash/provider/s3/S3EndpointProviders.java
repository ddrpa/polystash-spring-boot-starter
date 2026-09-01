package cc.ddrpa.dorian.polystash.provider.s3;

import software.amazon.awssdk.endpoints.Endpoint;
import software.amazon.awssdk.services.s3.endpoints.S3EndpointParams;
import software.amazon.awssdk.services.s3.endpoints.S3EndpointProvider;

import java.net.URI;
import java.util.concurrent.CompletableFuture;

/**
 * S3 endpoint helpers that preserve a context-path on the override URI.
 * <p>
 * AWS SDK may drop the path component of {@code endpointOverride}. When the
 * configured endpoint contains a non-root path, a custom
 * {@link S3EndpointProvider} rebuilds the URL so requests look like
 * {@code https://host/context-path/bucket/key} under path-style access.
 */
final class S3EndpointProviders {

    private S3EndpointProviders() {
    }

    static boolean hasContextPath(URI endpoint) {
        String path = endpoint.getPath();
        return path != null && !path.isEmpty() && !"/".equals(path);
    }

    static String normalizeContextPath(URI endpoint) {
        String path = endpoint.getPath();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            return "";
        }
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        return path;
    }

    static S3EndpointProvider contextPathProvider(URI endpoint, boolean pathStyle) {
        String contextPath = normalizeContextPath(endpoint);
        String authority = endpoint.getScheme() + "://" + endpoint.getAuthority();
        return new S3EndpointProvider() {
            @Override
            public CompletableFuture<Endpoint> resolveEndpoint(S3EndpointParams endpointParams) {
                StringBuilder url = new StringBuilder(authority).append(contextPath);
                if (pathStyle) {
                    String bucket = endpointParams.bucket();
                    if (bucket != null && !bucket.isEmpty()) {
                        url.append('/').append(bucket);
                    }
                }
                return CompletableFuture.completedFuture(
                        Endpoint.builder().url(URI.create(url.toString())).build());
            }
        };
    }

    static String rewritePresignedUrl(URI endpoint, String presignedUrl) {
        String contextPath = normalizeContextPath(endpoint);
        if (contextPath.isEmpty()) {
            return presignedUrl;
        }
        URI presigned = URI.create(presignedUrl);
        String path = presigned.getPath() == null ? "" : presigned.getPath();
        if (path.startsWith(contextPath + "/") || path.equals(contextPath)) {
            return presignedUrl;
        }
        String rewrittenPath = contextPath + path;
        StringBuilder builder = new StringBuilder();
        builder.append(presigned.getScheme()).append("://").append(presigned.getAuthority()).append(rewrittenPath);
        if (presigned.getRawQuery() != null) {
            builder.append('?').append(presigned.getRawQuery());
        }
        if (presigned.getRawFragment() != null) {
            builder.append('#').append(presigned.getRawFragment());
        }
        return builder.toString();
    }
}
