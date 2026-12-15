package com.labs64.netlicensing.util;

import java.time.Instant;

/** Verified authorization of one response signing key for one Licensee. */
record SigningCertificate(String publicKeyDigest, String licenseeNumber, Instant notBefore, Instant notAfter) {

    boolean isValidAt(final Instant instant) {
        return !instant.isBefore(notBefore) && instant.isBefore(notAfter);
    }
}
