/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.sign;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.Enumeration;

/**
 * 生成<b>自签证书</b>（自己给自己签发），用于本地联调、演示和自动化测试。
 */
public final class PdfSelfSignedCertificate {

    private static final Logger log = LoggerFactory.getLogger(PdfSelfSignedCertificate.class);

        /** 默认密码，与导出的 .p12 一起用。 */
    public static final char[] DEFAULT_PASSWORD = "changeit".toCharArray();

    private static final int DEFAULT_VALID_YEARS = 10;

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            try {
                Security.addProvider(new BouncyCastleProvider());
            } catch (SecurityException e) {
                log.debug("无法注册 BouncyCastle Provider: {}", e.getMessage());
            }
        }
    }

    private PdfSelfSignedCertificate() {
    }

    /**
     * 生成自签证书并写成 PKCS#12 文件（.
     *
     * @param p12         输出文件（父目录会自动创建）
     * @param password    打开 .p12 与私钥的密码，null 视为空密码
     * @param commonName  证书主体 CN，会显示在签名面板与验签结果里
     */
    public static X509Certificate writePkcs12(Path p12, char[] password, String commonName)
            throws IOException {
        return writePkcs12(p12, password, commonName, "Self-Signed", DEFAULT_VALID_YEARS);
    }

    /**
     * 生成自签证书并写成 PKCS#12 文件。
     *
     * @param organization 证书主体 O（单位名），null 用 "Self-Signed"
     * @param validYears   有效期（年），至少 1 年
     */
    public static X509Certificate writePkcs12(Path p12, char[] password, String commonName,
                                              String organization, int validYears)
            throws IOException {
        if (p12 == null) {
            throw new IllegalArgumentException("输出路径不能为 null");
        }
        char[] pwd = password == null ? new char[0] : password;
        KeyStore ks = newKeyStore(pwd, commonName, organization, validYears);
        Path parent = p12.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (OutputStream out = Files.newOutputStream(p12)) {
            ks.store(out, pwd);
        } catch (Exception e) {
            throw new IOException("写入 PKCS#12 失败: " + e.getMessage(), e);
        }
        return certificateOf(ks, pwd);
    }

    /**
     * 在内存里生成一对密钥 + 一张自签证书，装进 {@link KeyStore}。
     */
    public static KeyStore newKeyStore(char[] password, String commonName,
                                       String organization, int validYears) throws IOException {
        char[] pwd = password == null ? new char[0] : password;
        String cn = commonName == null || commonName.trim().isEmpty() ? "Self-Signed" : commonName.trim();
        String org = organization == null || organization.trim().isEmpty() ? "Self-Signed" : organization.trim();
        int years = Math.max(1, validYears);
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();

            X500Name subject = new X500Name("CN=" + cn + ",O=" + org + ",C=CN");
            Date from = new Date(System.currentTimeMillis() - 86_400_000L);
            Date to = new Date(System.currentTimeMillis() + years * 365L * 86_400_000L);

            JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                    subject, BigInteger.valueOf(System.currentTimeMillis()),
                    from, to, subject, keyPair.getPublic());
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
            builder.addExtension(Extension.keyUsage, true,
                    new KeyUsage(KeyUsage.digitalSignature | KeyUsage.nonRepudiation));

            ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .build(keyPair.getPrivate());
            X509Certificate cert = new JcaX509CertificateConverter()
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .getCertificate(builder.build(signer));

            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(null, null);
            ks.setKeyEntry("signer", keyPair.getPrivate(), pwd, new Certificate[]{cert});
            return ks;
        } catch (Exception e) {
            throw new IOException("生成自签证书失败: " + e.getMessage(), e);
        }
    }

        /** 从 .p12 里读第一张证书（用于核对主体、有效期）。 */
    public static X509Certificate readCertificate(Path p12, char[] password) throws IOException {
        if (p12 == null || !Files.isRegularFile(p12)) {
            throw new IOException("证书文件不存在: " + p12);
        }
        char[] pwd = password == null ? new char[0] : password;
        try (InputStream in = Files.newInputStream(p12)) {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(in, pwd);
            return certificateOf(ks, pwd);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("读取 PKCS#12 失败: " + e.getMessage(), e);
        }
    }

    private static X509Certificate certificateOf(KeyStore ks, char[] password) throws IOException {
        try {
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (!ks.isKeyEntry(alias)) {
                    continue;
                }
                Certificate cert = ks.getCertificate(alias);
                if (cert instanceof X509Certificate) {
                    return (X509Certificate) cert;
                }
            }
            throw new IOException("KeyStore 里没有可用的 X.509 证书");
        } catch (java.security.KeyStoreException e) {
            throw new IOException("读取证书失败: " + e.getMessage(), e);
        }
    }

}
