package com.fintech.core.auth.internal;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.annotation.PostConstruct;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.UUID;

@Component
public class JwtKeyProvider {

    private final boolean prodProfile;
    private final String configuredKeyId;
    private final String configuredPrivateKeyPem;
    private final String configuredPublicKeyPem;
    private final String configuredNinHmacSecret;

    private volatile String keyId;
    private volatile RSAPrivateKey privateKey;
    private volatile RSAPublicKey publicKey;

    public JwtKeyProvider(JwtProperties properties, Environment environment) {
        this.prodProfile = environment.acceptsProfiles(Profiles.of("prod"));
        this.configuredKeyId = properties.getKeyId();
        this.configuredPrivateKeyPem = properties.getPrivateKeyPem();
        this.configuredPublicKeyPem = properties.getPublicKeyPem();
        this.configuredNinHmacSecret = properties.getNinHmacSecret();
    }

    @PostConstruct
    void initializeKeys() {
        boolean missingExternalKeys = isBlank(configuredKeyId)
                || isBlank(configuredPrivateKeyPem)
                || isBlank(configuredPublicKeyPem);

        if (prodProfile && missingExternalKeys) {
            throw new IllegalStateException(
                    "Production profile requires app.security.jwt.key-id, private-key-pem, and public-key-pem");
        }
        if (prodProfile && (isBlank(configuredNinHmacSecret)
                || JwtProperties.DEFAULT_DEV_NIN_HMAC_SECRET.equals(configuredNinHmacSecret.trim()))) {
            throw new IllegalStateException(
                    "Production profile requires a non-default app.security.jwt.nin-hmac-secret");
        }

        if (!missingExternalKeys) {
            this.keyId = configuredKeyId.trim();
            this.privateKey = parsePrivateKey(configuredPrivateKeyPem);
            this.publicKey = parsePublicKey(configuredPublicKeyPem);
        } else {
            KeyPair keyPair = generateEphemeralRsa2048KeyPair();
            this.keyId = isBlank(configuredKeyId)
                    ? "dev-rsa-" + UUID.randomUUID()
                    : configuredKeyId.trim();
            this.privateKey = (RSAPrivateKey) keyPair.getPrivate();
            this.publicKey = (RSAPublicKey) keyPair.getPublic();
        }
    }

    public String getKeyId() {
        return keyId;
    }

    public byte[] getPublicKeyEncoded() {
        return publicKey.getEncoded();
    }

    public String sign(JWTClaimsSet claims) {
        try {
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                    .keyID(keyId)
                    .type(JOSEObjectType.JWT)
                    .build();
            SignedJWT jwt = new SignedJWT(header, claims);
            jwt.sign(new RSASSASigner(privateKey));
            return jwt.serialize();
        } catch (JOSEException ex) {
            throw new IllegalStateException("Failed to sign RS256 JWT", ex);
        }
    }

    public boolean verifySignature(SignedJWT jwt) {
        try {
            return jwt.verify(new RSASSAVerifier(publicKey));
        } catch (JOSEException ex) {
            return false;
        }
    }

    private static KeyPair generateEphemeralRsa2048KeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048, new SecureRandom());
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("RSA KeyPairGenerator unavailable", ex);
        }
    }

    private static RSAPrivateKey parsePrivateKey(String pem) {
        try {
            byte[] der = decodePem(pem, "PRIVATE KEY");
            KeyFactory kf = KeyFactory.getInstance("RSA");
            return (RSAPrivateKey) kf.generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (NoSuchAlgorithmException | InvalidKeySpecException | IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid RSA PKCS#8 private key PEM", ex);
        }
    }

    private static RSAPublicKey parsePublicKey(String pem) {
        try {
            byte[] der = decodePem(pem, "PUBLIC KEY");
            KeyFactory kf = KeyFactory.getInstance("RSA");
            return (RSAPublicKey) kf.generatePublic(new X509EncodedKeySpec(der));
        } catch (NoSuchAlgorithmException | InvalidKeySpecException | IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid RSA X.509 public key PEM", ex);
        }
    }

    private static byte[] decodePem(String pem, String label) {
        String normalized = pem
                .replace("\\n", "\n")
                .replace("\\r", "")
                .replace("-----BEGIN " + label + "-----", "")
                .replace("-----END " + label + "-----", "")
                .replaceAll("\\s+", "");
        return Base64.getDecoder().decode(normalized);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
