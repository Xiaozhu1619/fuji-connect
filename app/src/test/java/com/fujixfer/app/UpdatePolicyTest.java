package com.fujixfer.app;

import java.net.URL;
import java.util.Set;

public final class UpdatePolicyTest {
    private static final String APP = "com.fujisuper.transfer";
    private static final Set<String> SIGNERS = Set.of("installed");

    private static boolean accepts(String pkg, long code, Set<String> signers, String name) {
        return UpdatePolicy.matches(APP, 59, SIGNERS, "v1.0.30", pkg, code, signers, name);
    }

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }

    public static void main(String[] args) throws Exception {
        check(UpdatePolicy.allowed(new URL("https://github.com/Xiaozhu1619/fuji-connect/releases/download/v1.0.30/FujiConnect-1.0.30.apk")), "release");
        check(UpdatePolicy.allowed(new URL("https://release-assets.githubusercontent.com/test")), "CDN");
        check(!UpdatePolicy.allowed(new URL("http://github.com/test")), "plaintext");
        check(!UpdatePolicy.allowed(new URL("https://github.com.example.org/test")), "unrelated host");
        check(!UpdatePolicy.allowed(new URL("https://github.com:8080/test")), "unexpected port");
        check(accepts(APP, 60, SIGNERS, "1.0.30"), "upgrade");
        check(!accepts(APP, 59, SIGNERS, "1.0.30"), "same code");
        check(!accepts(APP, 58, SIGNERS, "1.0.30"), "downgrade");
        check(!accepts("other.app", 60, SIGNERS, "1.0.30"), "wrong package");
        check(!accepts(APP, 60, null, "1.0.30"), "unsigned");
        check(!accepts(APP, 60, Set.of("different"), "1.0.30"), "different key");
        check(!accepts(APP, 60, SIGNERS, "1.0.31"), "wrong tag");
        System.out.println("12 update checks passed");
    }
}
