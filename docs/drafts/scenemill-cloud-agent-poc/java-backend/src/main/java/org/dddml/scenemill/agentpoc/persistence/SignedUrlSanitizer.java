package org.dddml.scenemill.agentpoc.persistence;

import java.util.regex.Pattern;

/**
 * Redacts private media presigned URL query parameters (AWS S3 / Volcengine TOS / OSS)
 * before any event payload is persisted to `agent_session_event` or emitted to logs.
 */
public final class SignedUrlSanitizer {

    private static final Pattern SIGNED_QUERY_PARAM = Pattern.compile(
            "(?i)([?&](?:X-Amz-Signature|X-Amz-Credential|X-Amz-Security-Token|x-tos-signature|x-tos-security-token|Signature|OSSAccessKeyId)=)[^&\"'\\s\\\\]+"
    );

    private SignedUrlSanitizer() {
    }

    public static String sanitizeJson(String json) {
        if (json == null || json.isEmpty()) {
            return json;
        }
        return SIGNED_QUERY_PARAM.matcher(json).replaceAll("$1[REDACTED]");
    }
}
