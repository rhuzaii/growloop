package com.growloop.business.api;

import com.growloop.platform.web.ApiException;
import org.springframework.http.HttpStatus;

/** ETag = quoted resource version; If-Match must name the current version (Phase 2 C9). */
final class ETags {

    private ETags() {
    }

    static String of(long version) {
        return "\"" + version + "\"";
    }

    static long parse(String ifMatch) {
        try {
            return Long.parseLong(ifMatch.replaceFirst("^W/", "").replace("\"", "").trim());
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "PRECONDITION_FAILED", "Precondition failed",
                    "If-Match must contain the ETag of the current version.");
        }
    }
}
