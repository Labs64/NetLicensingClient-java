package com.labs64.netlicensing.util;

import java.io.StringReader;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.util.Base64;
import java.util.Objects;

import javax.xml.XMLConstants;
import javax.xml.crypto.dsig.DigestMethod;
import javax.xml.crypto.dsig.SignatureMethod;
import javax.xml.crypto.dsig.Transform;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMValidateContext;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import com.labs64.netlicensing.domain.Constants;
import com.labs64.netlicensing.exception.BadSignatureException;
import com.labs64.netlicensing.schema.context.Netlicensing;

/**
 * Verifies a signed NetLicensing response and, if the request sent one, its nonce.
 * <p>
 * A response signed by NetLicensing Core is verified directly with the given public key. A response with a
 * {@code SigningCertificate} item, such as one from an offline NetLicensing Agent, is signed by another key; the given
 * public key then verifies the certificate, and the certificate names the digest of the signing key. The response
 * decides which check applies. Both checks start from the given public key, so adding or removing the item cannot
 * make a response pass.
 */
public final class ResponseVerifier {

    private static final String CONTEXT_NAMESPACE = "http://netlicensing.labs64.com/schema/context";
    private static final String XMLDSIG_NAMESPACE = "http://www.w3.org/2000/09/xmldsig#";
    private static final String XML_SIGNATURE_ELEMENT = "Signature";
    private static final String ITEMS_ELEMENT = "items";
    private static final String ITEM_ELEMENT = "item";
    private static final String PROPERTY_ELEMENT = "property";

    private ResponseVerifier() {
    }

    /**
     * Verify a signed response.
     *
     * @param responseXml
     *                                raw response XML
     * @param publicKey
     *                                public key that verifies the response, usually that of the Licensee API key
     * @param expectedLicensee
     *                                Licensee number used for validation; required for a response with a
     *                                {@code SigningCertificate} item
     * @param expectedNonce
     *                                nonce sent with the request, or {@code null} if none was sent; a response signed
     *                                by NetLicensing Core without a nonce is accepted
     * @throws BadSignatureException
     *                                if the response does not verify, or its nonce differs from the expected one
     */
    public static void verify(final String responseXml, final PublicKey publicKey, final String expectedLicensee,
            final String expectedNonce) throws BadSignatureException {
        verify(responseXml, publicKey, expectedLicensee, expectedNonce, Clock.systemUTC());
    }

    /**
     * Verify a signed response, with the public key given as PEM or Base64.
     *
     * @param responseXml
     *                                raw response XML
     * @param publicKey
     *                                PEM or Base64-encoded public key that verifies the response, usually that of
     *                                the Licensee API key
     * @param expectedLicensee
     *                                Licensee number used for validation; required for a response with a
     *                                {@code SigningCertificate} item
     * @param expectedNonce
     *                                nonce sent with the request, or {@code null} if none was sent; a response signed
     *                                by NetLicensing Core without a nonce is accepted
     * @throws BadSignatureException
     *                                if the response does not verify, or its nonce differs from the expected one
     */
    public static void verify(final String responseXml, final String publicKey, final String expectedLicensee,
            final String expectedNonce) throws BadSignatureException {
        final PublicKey key;
        try {
            key = SignatureUtils.readPublicKey(SignatureUtils.cleansePublicKey(requireText(publicKey, "Public key")));
        } catch (final Exception e) {
            throw failure("Public key is malformed.", e);
        }
        verify(responseXml, key, expectedLicensee, expectedNonce);
    }

    static void verify(final String responseXml, final PublicKey publicKey, final String expectedLicensee,
            final String expectedNonce, final Clock clock) throws BadSignatureException {
        try {
            Objects.requireNonNull(publicKey, "Public key is missing.");
            Objects.requireNonNull(clock, "Clock is missing.");

            final Document document = parseSecurely(responseXml);
            final Element root = document.getDocumentElement();
            if (!CONTEXT_NAMESPACE.equals(root.getNamespaceURI()) || !"netlicensing".equals(root.getLocalName())) {
                throw new IllegalArgumentException("Unexpected response root.");
            }

            final Element signingCertificate = findSigningCertificateItem(root);
            if (signingCertificate == null) {
                SignatureUtils.check(JAXBUtils.readObjectFromString(responseXml, Netlicensing.class), publicKey);
            } else {
                verifyCertificateSigned(document, root, signingCertificate, publicKey, expectedLicensee, clock);
            }

            checkNonce(root, expectedNonce, signingCertificate != null);
        } catch (final Exception e) {
            throw failure("Response verification failed.", e);
        }
    }

    /**
     * A NetLicensing Core version without nonce support signs responses without a nonce. Such a response is accepted
     * as before nonce support existed, so a replay is detected only for responses that return a nonce. The signature
     * covers the nonce, so it cannot be removed from a response that has one. Certificate-signed responses come only
     * from servers that return the nonce, so for them a missing nonce is an error.
     */
    static void checkNonce(final Element root, final String expectedNonce, final boolean certificateSigned) {
        if (expectedNonce == null || expectedNonce.isBlank()) {
            return;
        }
        if (!certificateSigned && !root.hasAttribute(Constants.Validation.NONCE)) {
            return;
        }
        if (!expectedNonce.equals(root.getAttribute(Constants.Validation.NONCE))) {
            throw new IllegalArgumentException("Response nonce does not match the request nonce.");
        }
    }

    /**
     * The XML signature of a certificate-signed response covers the received bytes, so this check works on the
     * parsed document, with a fixed signature profile.
     */
    private static void verifyCertificateSigned(final Document document, final Element root,
            final Element signingCertificate, final PublicKey licenseeApiKeyPublicKey, final String expectedLicensee,
            final Clock clock) throws Exception {
        requireText(expectedLicensee, "Expected Licensee number");

        if (document.getElementsByTagNameNS(XMLDSIG_NAMESPACE, XML_SIGNATURE_ELEMENT).getLength() != 1) {
            throw new IllegalArgumentException("Signed response must contain exactly one signature.");
        }

        final Element signature = requireSingleDirectChild(root, XMLDSIG_NAMESPACE, XML_SIGNATURE_ELEMENT);
        enforceSignatureProfile(signature);

        final String compactCertificate = requireProperty(signingCertificate,
                Constants.SigningCertificate.CERTIFICATE);
        final String encodedPublicKey = requireProperty(signingCertificate, Constants.SigningCertificate.PUBLIC_KEY);
        final SigningCertificate certificate = SigningCertificateVerifier.verify(compactCertificate,
                licenseeApiKeyPublicKey);

        if (!expectedLicensee.equals(certificate.licenseeNumber())) {
            throw new IllegalArgumentException("Signing certificate Licensee scope does not match request.");
        }

        if (!certificate.isValidAt(clock.instant())) {
            throw new IllegalArgumentException("Signing certificate is not currently valid.");
        }

        final PublicKey signingPublicKey = decodeRsaPublicKey(encodedPublicKey);
        if (!MessageDigest.isEqual(decodeDigest(certificate.publicKeyDigest()), digest(signingPublicKey))) {
            throw new IllegalArgumentException("Signing public key does not match its certificate.");
        }

        final DOMValidateContext validationContext = new DOMValidateContext(signingPublicKey, signature);
        validationContext.setProperty("org.jcp.xml.dsig.secureValidation", Boolean.TRUE);
        if (!XMLSignatureFactory.getInstance("DOM").unmarshalXMLSignature(validationContext)
                .validate(validationContext)) {
            throw new IllegalArgumentException("Response signature is invalid.");
        }
    }

    private static Document parseSecurely(final String responseXml) throws Exception {
        requireText(responseXml, "Response");

        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");

        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(responseXml)));
    }

    /**
     * Returns the certificate item, or {@code null} if the response has none. The item must be unique in the whole
     * document and a direct child of the root items, so that the verifier and a reader of the response items cannot
     * see different certificates.
     */
    private static Element findSigningCertificateItem(final Element root) {
        final String type = Constants.SigningCertificate.SIGNING_CERTIFICATE_TYPE;
        final NodeList candidates = root.getElementsByTagNameNS(CONTEXT_NAMESPACE, ITEM_ELEMENT);
        Element found = null;
        for (int i = 0; i < candidates.getLength(); i++) {
            final Element item = (Element) candidates.item(i);
            if (!type.equals(item.getAttribute("type"))) {
                continue;
            }
            if (found != null) {
                throw new IllegalArgumentException("Duplicate '" + type + "' item.");
            }
            found = item;
        }
        if (found != null
                && found.getParentNode() != requireSingleDirectChild(root, CONTEXT_NAMESPACE, ITEMS_ELEMENT)) {
            throw new IllegalArgumentException("'" + type + "' item is not a direct child of the response items.");
        }
        return found;
    }

    private static String requireProperty(final Element item, final String name) {
        Element found = null;
        for (Node node = item.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && CONTEXT_NAMESPACE.equals(element.getNamespaceURI())
                    && PROPERTY_ELEMENT.equals(element.getLocalName()) && name.equals(element.getAttribute("name"))) {
                if (found != null) {
                    throw new IllegalArgumentException("Duplicate '" + name + "' property.");
                }
                found = element;
            }
        }
        if (found == null) {
            throw new IllegalArgumentException("Missing '" + name + "' property.");
        }
        return requireText(found.getTextContent().trim(), "Property '" + name + "'");
    }

    private static PublicKey decodeRsaPublicKey(final String encodedPublicKey) {
        try {
            return KeyFactory.getInstance("RSA").generatePublic(
                    new X509EncodedKeySpec(Base64.getDecoder().decode(encodedPublicKey)));
        } catch (final GeneralSecurityException | RuntimeException e) {
            throw new IllegalArgumentException("Signing public key is malformed.", e);
        }
    }

    private static byte[] digest(final PublicKey publicKey) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(publicKey.getEncoded());
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable.", e);
        }
    }

    private static byte[] decodeDigest(final String digest) {
        requireText(digest, "Public key digest");
        try {
            return Base64.getUrlDecoder().decode(digest);
        } catch (final IllegalArgumentException e) {
            throw new IllegalArgumentException("Public key digest is not valid Base64URL.", e);
        }
    }

    private static void enforceSignatureProfile(final Element signature) {
        final Element signatureMethod = requireSingleDescendant(signature, XMLDSIG_NAMESPACE, "SignatureMethod");
        if (!SignatureMethod.RSA_SHA256.equals(signatureMethod.getAttribute("Algorithm"))) {
            throw new IllegalArgumentException("Unexpected response signature algorithm.");
        }

        final Element reference = requireSingleDescendant(signature, XMLDSIG_NAMESPACE, "Reference");
        if (!"".equals(reference.getAttribute("URI"))) {
            throw new IllegalArgumentException("Response signature must reference the document root.");
        }

        final Element digestMethod = requireSingleDescendant(reference, XMLDSIG_NAMESPACE, "DigestMethod");
        if (!DigestMethod.SHA256.equals(digestMethod.getAttribute("Algorithm"))) {
            throw new IllegalArgumentException("Unexpected response digest algorithm.");
        }

        final NodeList transforms = reference.getElementsByTagNameNS(XMLDSIG_NAMESPACE, "Transform");
        if (transforms.getLength() != 1
                || !Transform.ENVELOPED.equals(((Element) transforms.item(0)).getAttribute("Algorithm"))) {
            throw new IllegalArgumentException("Unexpected response signature transforms.");
        }
    }

    private static String requireText(final String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is missing.");
        }
        return value;
    }

    private static Element requireSingleDirectChild(final Element parent, final String namespace,
            final String localName) {
        Element found = null;
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && namespace.equals(element.getNamespaceURI())
                    && localName.equals(element.getLocalName())) {
                if (found != null) {
                    throw new IllegalArgumentException("Duplicate '" + localName + "' element.");
                }
                found = element;
            }
        }
        if (found == null) {
            throw new IllegalArgumentException("Missing '" + localName + "' element.");
        }
        return found;
    }

    private static Element requireSingleDescendant(final Element parent, final String namespace,
            final String localName) {
        final NodeList nodes = parent.getElementsByTagNameNS(namespace, localName);
        if (nodes.getLength() != 1) {
            throw new IllegalArgumentException("Expected exactly one '" + localName + "' element.");
        }
        return (Element) nodes.item(0);
    }

    private static BadSignatureException failure(final String message, final Exception cause) {
        if (cause instanceof BadSignatureException badSignatureException) {
            return badSignatureException;
        }
        return new BadSignatureException(message, cause);
    }

}
