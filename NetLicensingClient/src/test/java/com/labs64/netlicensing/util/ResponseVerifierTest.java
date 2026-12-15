package com.labs64.netlicensing.util;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.StringReader;
import java.io.StringWriter;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;

import javax.xml.crypto.dsig.CanonicalizationMethod;
import javax.xml.crypto.dsig.DigestMethod;
import javax.xml.crypto.dsig.Reference;
import javax.xml.crypto.dsig.SignatureMethod;
import javax.xml.crypto.dsig.SignedInfo;
import javax.xml.crypto.dsig.Transform;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMSignContext;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.xml.sax.InputSource;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import com.labs64.netlicensing.exception.BadSignatureException;

public class ResponseVerifierTest {

    private static final String NONCE = "00112233445566778899aabbccddeeff";
    private static final String LICENSEE_NUMBER = "I-001";
    private static final String VALIDATION_ITEM =
            "<item type=\"ProductModuleValidation\"><property name=\"valid\">true</property></item>";

    private KeyPair licenseeKeyPair;
    private KeyPair signingKeyPair;

    @BeforeEach
    public void setUp() throws Exception {
        final KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        licenseeKeyPair = generator.generateKeyPair();
        signingKeyPair = generator.generateKeyPair();
    }

    @Test
    public void verifiesCompleteResponseTrustChain() throws Exception {
        final String response = createSignedResponse(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS));

        assertDoesNotThrow(() -> ResponseVerifier.verify(response,
                licenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));
    }

    @Test
    public void acceptsPemEncodedLicenseePublicKey() throws Exception {
        final String response = createSignedResponse(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS));
        final String publicKey = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getEncoder().encodeToString(licenseeKeyPair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";

        assertDoesNotThrow(() -> ResponseVerifier.verify(response, publicKey, LICENSEE_NUMBER, NONCE));
    }

    @Test
    public void rejectsModifiedResponse() throws Exception {
        final String response = createSignedResponse(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS));
        final String modifiedResponse = response.replace("<property name=\"valid\">true<",
                "<property name=\"valid\">false<");

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(modifiedResponse,
                licenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));
    }

    @Test
    public void rejectsResponseSignedByUncertifiedKey() throws Exception {
        final String response = signResponse(VALIDATION_ITEM);

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                licenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));
    }

    @Test
    public void rejectsDuplicateSigningCertificateItem() throws Exception {
        final String item = certificateItem(createCertificate(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS), 1, new JWSHeader.Builder(JWSAlgorithm.RS256).build(), false));
        final String response = signResponse(item + item + VALIDATION_ITEM);

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                licenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));
    }

    @Test
    public void rejectsCertificateSignedResponseWithoutExpectedLicensee() throws Exception {
        final String response = createSignedResponse(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS));

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                licenseeKeyPair.getPublic(), null, NONCE));
    }

    @Test
    public void rejectsDifferentNonce() throws Exception {
        final String response = createSignedResponse(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS));

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                licenseeKeyPair.getPublic(), LICENSEE_NUMBER, "ffeeddccbbaa99887766554433221100"));
    }

    @Test
    public void rejectsMissingNonceOnlyWhenOneWasSent() throws Exception {
        final String item = certificateItem(createCertificate(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS), 1, new JWSHeader.Builder(JWSAlgorithm.RS256).build(), false));
        final String response = signResponse(item + VALIDATION_ITEM, null);

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                licenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));
        assertDoesNotThrow(() -> ResponseVerifier.verify(response, licenseeKeyPair.getPublic(), LICENSEE_NUMBER,
                null));
    }

    @Test
    public void verifiesCoreSignedResponse() throws Exception {
        final String response = resource("xmldsig/xml-signed-nlic-01.xml");

        assertDoesNotThrow(() -> ResponseVerifier.verify(response, resource("xmldsig/rsa_public.pem"), null, null));
    }

    @Test
    public void acceptsCoreSignedResponseWithoutNonceFromServerWithoutNonceSupport() throws Exception {
        final String response = resource("xmldsig/xml-signed-nlic-01.xml");

        assertDoesNotThrow(() -> ResponseVerifier.verify(response, resource("xmldsig/rsa_public.pem"), null, NONCE));
    }

    @Test
    public void nonceCheckRequiresTheNonceOnlyFromCertificateSignedResponses() throws Exception {
        final org.w3c.dom.Element withoutNonce = root("");
        assertDoesNotThrow(() -> ResponseVerifier.checkNonce(withoutNonce, NONCE, false));
        assertThrows(IllegalArgumentException.class, () -> ResponseVerifier.checkNonce(withoutNonce, NONCE, true));
    }

    @Test
    public void nonceCheckRejectsDifferentNonceOnBothPaths() throws Exception {
        final org.w3c.dom.Element other = root(" nonce=\"other\"");
        assertThrows(IllegalArgumentException.class, () -> ResponseVerifier.checkNonce(other, NONCE, false));
        assertThrows(IllegalArgumentException.class, () -> ResponseVerifier.checkNonce(other, NONCE, true));

        final org.w3c.dom.Element empty = root(" nonce=\"\"");
        assertThrows(IllegalArgumentException.class, () -> ResponseVerifier.checkNonce(empty, NONCE, false));
    }

    @Test
    public void nonceCheckAcceptsMatchingNonceAndSkipsWhenNoneWasSent() throws Exception {
        final org.w3c.dom.Element matching = root(" nonce=\"" + NONCE + "\"");
        assertDoesNotThrow(() -> ResponseVerifier.checkNonce(matching, NONCE, false));
        assertDoesNotThrow(() -> ResponseVerifier.checkNonce(matching, NONCE, true));
        assertDoesNotThrow(() -> ResponseVerifier.checkNonce(root(""), null, true));
    }

    @Test
    public void rejectsCoreSignedResponseWithWrongKey() throws Exception {
        final String response = resource("xmldsig/xml-signed-nlic-01.xml");

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                resource("xmldsig/rsa_public_wrong.pem"), null, null));
    }

    @Test
    public void rejectsCertificateOutsideItsValidityPeriod() throws Exception {
        final String response = createSignedResponse(Instant.now().minus(2, ChronoUnit.DAYS),
                Instant.now().minus(1, ChronoUnit.DAYS));

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                licenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));
    }

    @Test
    public void rejectsCertificateSignedByUnexpectedLicenseeKey() throws Exception {
        final String response = createSignedResponse(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS));
        final KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        final KeyPair unexpectedLicenseeKeyPair = generator.generateKeyPair();

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                unexpectedLicenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));
    }

    @Test
    public void rejectsUnsupportedCertificateVersion() throws Exception {
        final String response = createSignedResponse(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS), 2);

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                licenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));
    }

    @Test
    public void certificateVerifierAcceptsExtensionsAndRejectsUnknownCriticalHeaders() throws Exception {
        final String digest = Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256").digest(signingKeyPair.getPublic().getEncoded()));
        final Instant now = Instant.now();
        final JWTClaimsSet claims = new JWTClaimsSet.Builder().claim("version", 1)
                .claim("publicKeyDigest", digest).claim("licenseeNumber", LICENSEE_NUMBER)
                .claim("notBefore", now.getEpochSecond()).claim("notAfter", now.plusSeconds(60).getEpochSecond())
                .claim("certificateId", "cert-1").build();
        final SignedJWT extended = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("key-2").build(),
                claims);
        extended.sign(new RSASSASigner(licenseeKeyPair.getPrivate()));
        assertDoesNotThrow(() -> SigningCertificateVerifier.verify(extended.serialize(), licenseeKeyPair.getPublic()));

        final SignedJWT critical = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .customParam("policy", "required").criticalParams(java.util.Set.of("policy")).build(), claims);
        critical.sign(new RSASSASigner(licenseeKeyPair.getPrivate()));
        assertThrows(IllegalArgumentException.class,
                () -> SigningCertificateVerifier.verify(critical.serialize(), licenseeKeyPair.getPublic()));
    }

    @Test
    public void certificateVerifierRejectsUnencodedPayloadWithoutCriticalHeader() throws Exception {
        final String certificate = signedRawHeaderCertificate("{\"alg\":\"RS256\",\"b64\":false}", true);
        final IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> SigningCertificateVerifier.verify(certificate, licenseeKeyPair.getPublic()));
        org.junit.jupiter.api.Assertions.assertEquals("Unencoded signing certificate payload is not supported.",
                error.getMessage());
    }

    @Test
    public void certificateVerifierRejectsEmptyCriticalHeader() throws Exception {
        final String certificate = signedRawHeaderCertificate("{\"alg\":\"RS256\",\"crit\":[]}", false);
        final IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> SigningCertificateVerifier.verify(certificate, licenseeKeyPair.getPublic()));
        org.junit.jupiter.api.Assertions.assertEquals("Unsupported critical signing certificate header parameters.",
                error.getMessage());
    }

    @Test
    public void certificateVerifierRejectsInvalidValidityTimestamps() throws Exception {
        for (final String name : java.util.List.of("notBefore", "notAfter")) {
            for (final Number value : java.util.List.of(1700000000.9, 1e30, Long.MAX_VALUE)) {
                final JWTClaimsSet claims = new JWTClaimsSet.Builder().claim("version", 1)
                        .claim("publicKeyDigest", Base64.getUrlEncoder().withoutPadding().encodeToString(
                                java.security.MessageDigest.getInstance("SHA-256").digest(signingKeyPair.getPublic().getEncoded())))
                        .claim("licenseeNumber", LICENSEE_NUMBER)
                        .claim("notBefore", 1700000000L).claim("notAfter", 1800000000L).claim(name, value).build();
                final SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).build(), claims);
                jwt.sign(new RSASSASigner(licenseeKeyPair.getPrivate()));
                assertThrows(IllegalArgumentException.class,
                        () -> SigningCertificateVerifier.verify(jwt.serialize(), licenseeKeyPair.getPublic()));
            }
        }
    }

    @Test
    public void rejectsUnexpectedLicensee() throws Exception {
        final String response = createSignedResponse(Instant.now().minusSeconds(1),
                Instant.now().plus(1, ChronoUnit.DAYS));

        assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(response,
                licenseeKeyPair.getPublic(), "I-002", NONCE));
    }

    @Test
    public void publicVerifierAcceptsExtensionsAndRejectsCriticalHeaders() throws Exception {
        final Instant now = Instant.now();
        final JWSHeader extended = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("key-2").build();
        final String accepted = createSignedResponse(now.minusSeconds(1), now.plusSeconds(60), 1, extended, true);
        assertDoesNotThrow(() -> ResponseVerifier.verify(accepted,
                licenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));

        for (final JWSHeader header : java.util.List.of(
                new JWSHeader.Builder(JWSAlgorithm.RS256).customParam("policy", "required")
                        .criticalParams(java.util.Set.of("policy")).build(),
                new JWSHeader.Builder(JWSAlgorithm.RS256).criticalParams(java.util.Set.of("b64")).build())) {
            final String rejected = createSignedResponse(now.minusSeconds(1), now.plusSeconds(60), 1, header, true);
            assertThrows(BadSignatureException.class, () -> ResponseVerifier.verify(rejected,
                    licenseeKeyPair.getPublic(), LICENSEE_NUMBER, NONCE));
        }
    }

    @Test
    public void certificateVerifierRejectsInvalidVersionsAndMissingClaimsWithExtensions() throws Exception {
        final String digest = Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256").digest(signingKeyPair.getPublic().getEncoded()));
        for (final Object version : new Object[] { null, "1", 1.0, 1.5, 0, -1, 2 }) {
            final JWTClaimsSet claims = new JWTClaimsSet.Builder().serializeNullClaims(true).claim("version", version)
                    .claim("publicKeyDigest", digest).claim("licenseeNumber", LICENSEE_NUMBER)
                    .claim("notBefore", 1700000000L).claim("notAfter", 1800000000L)
                    .claim("extension", "value").build();
            final SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).build(), claims);
            jwt.sign(new RSASSASigner(licenseeKeyPair.getPrivate()));
            assertThrows(IllegalArgumentException.class,
                    () -> SigningCertificateVerifier.verify(jwt.serialize(), licenseeKeyPair.getPublic()));
        }
        for (final String missing : java.util.List.of("version", "publicKeyDigest", "licenseeNumber", "notBefore", "notAfter")) {
            final java.util.Map<String, Object> values = new java.util.HashMap<>();
            values.put("version", 1);
            values.put("publicKeyDigest", digest);
            values.put("licenseeNumber", LICENSEE_NUMBER);
            values.put("notBefore", 1700000000L);
            values.put("notAfter", 1800000000L);
            values.put("extension", "value");
            values.remove(missing);
            final JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder();
            values.forEach(builder::claim);
            final SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).build(), builder.build());
            jwt.sign(new RSASSASigner(licenseeKeyPair.getPrivate()));
            assertThrows(IllegalArgumentException.class,
                    () -> SigningCertificateVerifier.verify(jwt.serialize(), licenseeKeyPair.getPublic()));
        }
    }

    private String createSignedResponse(final Instant notBefore, final Instant notAfter) throws Exception {
        return createSignedResponse(notBefore, notAfter, 1);
    }

    private String signedRawHeaderCertificate(final String headerJson, final boolean unencoded) throws Exception {
        final java.nio.charset.Charset utf8 = java.nio.charset.StandardCharsets.UTF_8;
        final Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        final String digest = encoder.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
                .digest(signingKeyPair.getPublic().getEncoded()));
        final Instant now = Instant.now();
        final String payload = new JWTClaimsSet.Builder().claim("version", 1)
                .claim("publicKeyDigest", digest).claim("licenseeNumber", LICENSEE_NUMBER)
                .claim("notBefore", now.getEpochSecond()).claim("notAfter", now.plusSeconds(60).getEpochSecond())
                .build().toString();
        final String header = encoder.encodeToString(headerJson.getBytes(utf8));
        final String encodedPayload = encoder.encodeToString(payload.getBytes(utf8));
        final java.security.Signature signer = java.security.Signature.getInstance("SHA256withRSA");
        signer.initSign(licenseeKeyPair.getPrivate());
        signer.update((header + "." + (unencoded ? payload : encodedPayload)).getBytes(utf8));
        return header + "." + encodedPayload + "." + encoder.encodeToString(signer.sign());
    }

    private String createSignedResponse(final Instant notBefore, final Instant notAfter, final int version)
            throws Exception {
        return createSignedResponse(notBefore, notAfter, version,
                new JWSHeader.Builder(JWSAlgorithm.RS256).build(), false);
    }

    private String createSignedResponse(final Instant notBefore, final Instant notAfter, final int version,
            final JWSHeader header, final boolean extension) throws Exception {
        return signResponse(
                certificateItem(createCertificate(notBefore, notAfter, version, header, extension)) + VALIDATION_ITEM);
    }

    private String createCertificate(final Instant notBefore, final Instant notAfter, final int version,
            final JWSHeader header, final boolean extension) throws Exception {
        final String digest = Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256").digest(signingKeyPair.getPublic().getEncoded()));
        final JWTClaimsSet.Builder claimsBuilder = new JWTClaimsSet.Builder().claim("version", version)
                .claim("publicKeyDigest", digest).claim("licenseeNumber", LICENSEE_NUMBER)
                .claim("notBefore", notBefore.getEpochSecond()).claim("notAfter", notAfter.getEpochSecond());
        if (extension) {
            claimsBuilder.claim("certificateId", "cert-1");
        }
        final SignedJWT certificate = new SignedJWT(header, claimsBuilder.build());
        certificate.sign(new RSASSASigner(licenseeKeyPair.getPrivate()));
        return certificate.serialize();
    }

    private String certificateItem(final String certificate) {
        return "<item type=\"SigningCertificate\"><property name=\"certificate\">" + certificate
                + "</property><property name=\"publicKey\">"
                + Base64.getEncoder().encodeToString(signingKeyPair.getPublic().getEncoded())
                + "</property></item>";
    }

    private static org.w3c.dom.Element root(final String attributes) throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(
                "<netlicensing xmlns=\"http://netlicensing.labs64.com/schema/context\"" + attributes + "/>")))
                .getDocumentElement();
    }

    private static String resource(final String name) throws Exception {
        try (java.io.InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(name)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private String signResponse(final String items) throws Exception {
        return signResponse(items, NONCE);
    }

    private String signResponse(final String items, final String nonce) throws Exception {
        final String unsignedResponse = "<netlicensing xmlns=\"http://netlicensing.labs64.com/schema/context\""
                + (nonce == null ? "" : " nonce=\"" + nonce + "\"") + "><items>" + items + "</items></netlicensing>";

        final DocumentBuilderFactory documentBuilderFactory = DocumentBuilderFactory.newInstance();
        documentBuilderFactory.setNamespaceAware(true);
        final Document document = documentBuilderFactory.newDocumentBuilder()
                .parse(new InputSource(new StringReader(unsignedResponse)));
        final XMLSignatureFactory signatureFactory = XMLSignatureFactory.getInstance("DOM");
        final Transform transform = signatureFactory.newTransform(Transform.ENVELOPED,
                (javax.xml.crypto.dsig.spec.TransformParameterSpec) null);
        final Reference reference = signatureFactory.newReference("",
                signatureFactory.newDigestMethod(DigestMethod.SHA256, null), java.util.List.of(transform), null, null);
        final SignedInfo signedInfo = signatureFactory.newSignedInfo(
                signatureFactory.newCanonicalizationMethod(CanonicalizationMethod.INCLUSIVE,
                        (javax.xml.crypto.dsig.spec.C14NMethodParameterSpec) null),
                signatureFactory.newSignatureMethod(SignatureMethod.RSA_SHA256, null), java.util.List.of(reference));
        final XMLSignature signature = signatureFactory.newXMLSignature(signedInfo, null);
        final DOMSignContext signContext = new DOMSignContext(signingKeyPair.getPrivate(), document.getDocumentElement(),
                document.getDocumentElement().getFirstChild());
        signContext.setDefaultNamespacePrefix("");
        signature.sign(signContext);

        final StringWriter writer = new StringWriter();
        final javax.xml.transform.Transformer transformer = TransformerFactory.newInstance().newTransformer();
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no");
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        transformer.transform(new DOMSource(document), new StreamResult(writer));
        return writer.toString();
    }
}
