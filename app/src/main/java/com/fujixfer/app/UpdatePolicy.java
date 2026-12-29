package com.fujixfer.app;

import java.net.URL;
import java.util.Set;

/** Checks shared by the GitHub download and installer handoff. */
final class UpdatePolicy {
    private UpdatePolicy() {}

    static boolean allowed(URL url) {
        return "https".equals(url.getProtocol()) && url.getUserInfo() == null
                && (url.getPort() == -1 || url.getPort() == 443)
                && ("github.com".equals(url.getHost()) || url.getHost().endsWith(".githubusercontent.com"));
    }

    static boolean matches(String pkg, long code, Set<?> signers, String tag,
                           String candidatePkg, long candidateCode, Set<?> candidateSigners, String version) {
        String expected = tag.replaceFirst("^[vV]", "");
        return pkg.equals(candidatePkg) && code < candidateCode && expected.equals(version)
                && signers != null && !signers.isEmpty() && signers.equals(candidateSigners);
    }
}
