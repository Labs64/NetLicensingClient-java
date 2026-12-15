package com.labs64.netlicensing.util;

import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.text.ParseException;
import java.time.Instant;
import java.time.DateTimeException;
import java.util.Base64;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/** Verification-only parser for compact JWS response signing certificates. */
final class SigningCertificateVerifier {

    private static final int SHA_256_LENGTH = 32;
    private static final String VERSION = "version";
    private static final String PUBLIC_KEY_DIGEST = "publicKeyDigest";
    private static final String LICENSEE_NUMBER = "licenseeNumber";
    private static final String NOT_BEFORE = "notBefore";
    private static final String NOT_AFTER = "notAfter";
    private static final int CURRENT_VERSION = 1;

    private SigningCertificateVerifier() {
    }

    static SigningCertificate verify(final String compactJws, final PublicKey publicKey) {
        if (!(publicKey instanceof RSAPublicKey rsaPublicKey)) {
            throw new IllegalArgumentException("Signing certificate requires an RSA public key.");
        }

        final SignedJWT certificate = parse(compactJws);
        try {
            if (!certificate.verify(new RSASSAVerifier(rsaPublicKey))) {
                throw new IllegalArgumentException("Signing certificate signature is invalid.");
            }
            return readClaims(certificate.getJWTClaimsSet());
        } catch (final JOSEException | ParseException e) {
            throw new IllegalArgumentException("Signing certificate is invalid.", e);
        }
    }

    private static SignedJWT parse(final String compactJws) {
        requireText(compactJws, "Signing certificate");
        try {
            final SignedJWT certificate = SignedJWT.parse(compactJws);

            if (!JWSAlgorithm.RS256.equals(certificate.getHeader().getAlgorithm())) {
                throw new IllegalArgumentException("Unsupported signing certificate algorithm.");
            }

            if (!certificate.getHeader().isBase64URLEncodePayload()) {
                throw new IllegalArgumentException("Unencoded signing certificate payload is not supported.");
            }

            if (certificate.getHeader().getCriticalParams() != null) {
                throw new IllegalArgumentException("Unsupported critical signing certificate header parameters.");
            }

            return certificate;
        } catch (final ParseException e) {
            throw new IllegalArgumentException("Signing certificate is malformed.", e);
        }
    }

    private static SigningCertificate readClaims(final JWTClaimsSet claims) throws ParseException {
        if (requireLong(claims, VERSION) != CURRENT_VERSION) {
            throw new IllegalArgumentException("Unsupported signing certificate version.");
        }

        final Instant notBefore = requireInstant(claims, NOT_BEFORE);
        final Instant notAfter = requireInstant(claims, NOT_AFTER);
        if (!notAfter.isAfter(notBefore)) {
            throw new IllegalArgumentException("Signing certificate validity interval is invalid.");
        }

        return new SigningCertificate(requireDigest(requireString(claims, PUBLIC_KEY_DIGEST)),
                requireString(claims, LICENSEE_NUMBER), notBefore, notAfter);
    }

    private static long requireLong(final JWTClaimsSet claims, final String name) throws ParseException {
        final Object value = claims.getClaim(name);
        
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new ParseException("Claim '" + name + "' is not an integer.", 0);
        }
        
        return ((Number) value).longValue();
    }

    private static Instant requireInstant(final JWTClaimsSet claims, final String name) throws ParseException {
        try {
            return Instant.ofEpochSecond(requireLong(claims, name));
        } catch (final DateTimeException e) {
            throw new IllegalArgumentException("Signing certificate validity timestamp is invalid.", e);
        }
    }

    private static String requireString(final JWTClaimsSet claims, final String name) throws ParseException {
        return requireText(claims.getStringClaim(name), "Claim '" + name + "'");
    }

    private static String requireDigest(final String digest) {
        requireText(digest, "Public key digest");
        final byte[] decoded;
        try {
            decoded = Base64.getUrlDecoder().decode(digest);
        } catch (final IllegalArgumentException e) {
            throw new IllegalArgumentException("Public key digest is not valid Base64URL.", e);
        }

        if (decoded.length != SHA_256_LENGTH
                || !digest.equals(Base64.getUrlEncoder().withoutPadding().encodeToString(decoded))) {
            throw new IllegalArgumentException("Public key digest is not a canonical SHA-256 digest.");
        }

        return digest;
    }

    private static String requireText(final String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is missing.");
        }

        return value;
    }
}
