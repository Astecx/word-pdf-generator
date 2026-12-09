/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf;

import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;

import org.astec.wordpdf.sign.PdfSelfSignedCertificate;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Enumeration;

/**
 * 测试用的证书工具：生成自签证书、模拟"第三方签名服务"返回 CMS。
 */
final class TestCertificates {

    static final char[] DEFAULT_PASSWORD = PdfSelfSignedCertificate.DEFAULT_PASSWORD;

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private TestCertificates() {
    }

        /** 生成一张自签的 RSA 2048 证书并导出为 PKCS#12。 */
    static X509Certificate createP12(Path p12, String cn) throws Exception {
        return PdfSelfSignedCertificate.writePkcs12(p12, DEFAULT_PASSWORD, cn, "Logistics Demo", 10);
    }

        /** 从 PKCS#12 里读第一张证书，用于断言证书主体。 */
    static X509Certificate readCertificate(Path p12) throws Exception {
        return PdfSelfSignedCertificate.readCertificate(p12, DEFAULT_PASSWORD);
    }

    /**
     * 用 PKCS#12 里的私钥对内容生成 detached CMS（模拟"第三方签名服务"那侧做的事）。
     */
    static byte[] cms(Path p12, byte[] content) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(p12)) {
            ks.load(in, DEFAULT_PASSWORD);
        }
        String alias = firstKeyAlias(ks);
        PrivateKey key = (PrivateKey) ks.getKey(alias, DEFAULT_PASSWORD);
        Certificate[] chain = ks.getCertificateChain(alias);

        CMSSignedDataGenerator generator = new CMSSignedDataGenerator();
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
                .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                .build(key);
        generator.addSignerInfoGenerator(new JcaSignerInfoGeneratorBuilder(
                new JcaDigestCalculatorProviderBuilder()
                        .setProvider(BouncyCastleProvider.PROVIDER_NAME).build())
                .build(signer, (X509Certificate) chain[0]));
        generator.addCertificates(new JcaCertStore(Arrays.asList(chain)));
        return generator.generate(new CMSProcessableByteArray(content), false).getEncoded();
    }

    private static String firstKeyAlias(KeyStore ks) throws Exception {
        Enumeration<String> aliases = ks.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (ks.isKeyEntry(alias)) {
                return alias;
            }
        }
        throw new IllegalStateException("PKCS#12 里没有私钥条目");
    }
}
