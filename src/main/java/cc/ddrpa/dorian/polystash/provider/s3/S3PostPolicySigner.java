package cc.ddrpa.dorian.polystash.provider.s3;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds SigV4 POST form fields for browser direct-to-S3 uploads.
 */
final class S3PostPolicySigner {

    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter EXPIRATION =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private S3PostPolicySigner() {
    }

    static Map<String, String> sign(
            String bucket,
            String objectKey,
            String accessKey,
            String secretKey,
            String region,
            Instant expiration,
            String contentTypePrefix,
            Long contentLengthLowerLimit,
            Long contentLengthUpperLimit) {
        Instant now = Instant.now();
        String amzDate = AMZ_DATE.format(now);
        String dateStamp = DATE_STAMP.format(now);
        String credential = accessKey + "/" + dateStamp + "/" + region + "/s3/aws4_request";

        StringBuilder conditions = new StringBuilder();
        conditions.append("[{\"bucket\":\"").append(escapeJson(bucket)).append("\"},");
        conditions.append("[\"eq\",\"$key\",\"").append(escapeJson(objectKey)).append("\"],");
        conditions.append("{\"x-amz-algorithm\":\"AWS4-HMAC-SHA256\"},");
        conditions.append("{\"x-amz-credential\":\"").append(escapeJson(credential)).append("\"},");
        conditions.append("{\"x-amz-date\":\"").append(amzDate).append("\"}");

        if (contentTypePrefix != null && !contentTypePrefix.isEmpty()) {
            conditions.append(",[\"starts-with\",\"$Content-Type\",\"")
                    .append(escapeJson(contentTypePrefix)).append("\"]");
        }
        if (contentLengthLowerLimit != null && contentLengthUpperLimit != null
                && contentLengthLowerLimit < contentLengthUpperLimit) {
            conditions.append(",[\"content-length-range\",")
                    .append(contentLengthLowerLimit).append(',')
                    .append(contentLengthUpperLimit).append(']');
        }
        conditions.append(']');

        String policyJson = "{\"expiration\":\"" + EXPIRATION.format(expiration)
                + "\",\"conditions\":" + conditions + '}';
        String policyBase64 = Base64.getEncoder()
                .encodeToString(policyJson.getBytes(StandardCharsets.UTF_8));

        byte[] signingKey = getSignatureKey(secretKey, dateStamp, region, "s3");
        String signature = hex(hmacSha256(signingKey, policyBase64));

        Map<String, String> formData = new LinkedHashMap<>();
        formData.put("key", objectKey);
        formData.put("policy", policyBase64);
        formData.put("x-amz-algorithm", "AWS4-HMAC-SHA256");
        formData.put("x-amz-credential", credential);
        formData.put("x-amz-date", amzDate);
        formData.put("x-amz-signature", signature);
        return formData;
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static byte[] getSignatureKey(String key, String dateStamp, String regionName, String serviceName) {
        byte[] kDate = hmacSha256(("AWS4" + key).getBytes(StandardCharsets.UTF_8), dateStamp);
        byte[] kRegion = hmacSha256(kDate, regionName);
        byte[] kService = hmacSha256(kRegion, serviceName);
        return hmacSha256(kService, "aws4_request");
    }

    private static byte[] hmacSha256(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
