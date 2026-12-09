/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.sign;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Security;
import java.security.cert.CertPathBuilder;
import java.security.cert.CertStore;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXBuilderParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CertSelector;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * PDF 数字签名验签：判断"内容有没有被改过""证书是谁发的""是否受本机信任"。
 */
public final class PdfSignatureVerifier {

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            try {
                Security.addProvider(new BouncyCastleProvider());
            } catch (SecurityException ignore) {            }
        }
    }

    private PdfSignatureVerifier() {
    }

        /** 单个签名的验签结果。 */
    public static final class SignatureInfo {
        private final int index;
        private boolean integrityValid;
        private boolean trusted;
        private boolean coversWholeFile;
        private String error;

        private String signerName;
        private String reason;
        private String location;
        private String contactInfo;
        private Date signDate;

        private String subject;
        private String issuer;
        private Date certNotBefore;
        private Date certNotAfter;
        private String serial;

        private int contentLength;
        private int signatureLength;
        private String digestAlgorithm;
        private String signatureAlgorithm;

        SignatureInfo(int index) {
            this.index = index;
        }

                /** 第几个签名（从 0 开始，按文档里的签名顺序）。 */
        public int getIndex() {
            return index;
        }

                /** 内容是否与签名值吻合（false = 被篡改或签名结构损坏）。 */
        public boolean isIntegrityValid() {
            return integrityValid;
        }

                /** 证书链是否链到本机默认信任库（自签证书为 false）。 */
        public boolean isTrusted() {
            return trusted;
        }

                /** ByteRange 是否覆盖到文件末尾（false = 签名后又被追加了内容）。 */
        public boolean isCoversWholeFile() {
            return coversWholeFile;
        }

                /** 验签失败原因；通过时为 null。 */
        public String getError() {
            return error;
        }

        public String getSignerName() {
            return signerName;
        }

        public String getReason() {
            return reason;
        }

        public String getLocation() {
            return location;
        }

        public String getContactInfo() {
            return contactInfo;
        }

        public Date getSignDate() {
            return signDate;
        }

        public String getSubject() {
            return subject;
        }

        public String getIssuer() {
            return issuer;
        }

        public Date getCertNotBefore() {
            return certNotBefore;
        }

        public Date getCertNotAfter() {
            return certNotAfter;
        }

        public String getSerial() {
            return serial;
        }

                /** 被签名内容的字节数（ByteRange 覆盖的部分）。 */
        public int getContentLength() {
            return contentLength;
        }

                /** 签名值的字节数（CMS 结构，含填充）。 */
        public int getSignatureLength() {
            return signatureLength;
        }

        public String getDigestAlgorithm() {
            return digestAlgorithm;
        }

        public String getSignatureAlgorithm() {
            return signatureAlgorithm;
        }

                /** 一句话结论，例如 "有效（证书不受本机信任）"。 */
        public String getVerdict() {
            if (!integrityValid) {
                return "内容已变更，签名无效";
            }
            if (!coversWholeFile) {
                return "签名后文件被追加过内容，需谨慎";
            }
            return trusted ? "有效且受信任" : "有效（证书不受本机信任）";
        }

        @Override
        public String toString() {
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
            StringBuilder sb = new StringBuilder();
            sb.append("签名 #").append(index + 1).append("：").append(getVerdict());
            if (error != null) {
                sb.append("（").append(error).append("）");
            }
            if (signerName != null) {
                sb.append("\n  签署人  : ").append(signerName);
            }
            if (reason != null) {
                sb.append("\n  原因    : ").append(reason);
            }
            if (location != null) {
                sb.append("\n  地点    : ").append(location);
            }
            if (signDate != null) {
                sb.append("\n  签署时间: ").append(fmt.format(signDate));
            }
            if (subject != null) {
                sb.append("\n  证书主体: ").append(subject);
            }
            if (issuer != null) {
                sb.append("\n  颁发者  : ").append(issuer);
            }
            if (certNotBefore != null && certNotAfter != null) {
                sb.append("\n  证书有效期: ").append(fmt.format(certNotBefore))
                        .append(" ~ ").append(fmt.format(certNotAfter));
            }
            sb.append("\n  摘要/签名: ").append(digestAlgorithm).append(" / ").append(signatureAlgorithm);
            sb.append("\n  覆盖全文: ").append(coversWholeFile ? "是" : "否")
                    .append("（内容 ").append(contentLength)
                    .append(" bytes，签名值 ").append(signatureLength).append(" bytes）");
            return sb.toString();
        }
    }

        /** 验所有签名。没有签名时返回空列表。 */
    public static List<SignatureInfo> verify(Path pdf) throws IOException {
        if (pdf == null || !Files.isRegularFile(pdf)) {
            throw new IOException("PDF 不存在: " + pdf);
        }
        return verify(Files.readAllBytes(pdf));
    }

        /** 验所有签名（直接给文件字节，适合流式上传后立刻验）。 */
    public static List<SignatureInfo> verify(byte[] pdfBytes) throws IOException {
        if (pdfBytes == null || pdfBytes.length == 0) {
            throw new IllegalArgumentException("PDF 内容为空");
        }
        List<SignatureInfo> result = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            List<PDSignature> signatures = doc.getSignatureDictionaries();
            for (int i = 0; i < signatures.size(); i++) {
                result.add(check(signatures.get(i), pdfBytes, i));
            }
        }
        return result;
    }

        /** 验第 {@code index} 个签名（0 开始）。 */
    public static SignatureInfo verify(Path pdf, int index) throws IOException {
        List<SignatureInfo> all = verify(pdf);
        if (index < 0 || index >= all.size()) {
            throw new IndexOutOfBoundsException("PDF 里只有 " + all.size() + " 个签名，要求第 " + (index + 1) + " 个");
        }
        return all.get(index);
    }

        /** PDF 是否含数字签名。 */
    public static boolean isSigned(Path pdf) throws IOException {
        if (pdf == null || !Files.isRegularFile(pdf)) {
            return false;
        }
        try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
            return !doc.getSignatureDictionaries().isEmpty();
        }
    }

        /** 已打开文档是否含数字签名。 */
    public static boolean isSigned(PDDocument doc) {
        return doc != null && !doc.getSignatureDictionaries().isEmpty();
    }

        /** 签名个数。 */
    public static int count(Path pdf) throws IOException {
        if (pdf == null || !Files.isRegularFile(pdf)) {
            return 0;
        }
        try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
            return doc.getSignatureDictionaries().size();
        }
    }

        /** 一句话摘要，适合直接打日志。 */
    public static String summary(Path pdf) throws IOException {
        List<SignatureInfo> all = verify(pdf);
        if (all.isEmpty()) {
            return "未签名";
        }
        StringBuilder sb = new StringBuilder("共 " + all.size() + " 个签名：");
        for (SignatureInfo info : all) {
            sb.append("\n  #").append(info.getIndex() + 1).append(' ').append(info.getVerdict());
        }
        return sb.toString();
    }


    private static SignatureInfo check(PDSignature sig, byte[] pdfBytes, int index) {
        SignatureInfo info = new SignatureInfo(index);
        info.signerName = sig.getName();
        info.reason = sig.getReason();
        info.location = sig.getLocation();
        info.contactInfo = sig.getContactInfo();
        if (sig.getSignDate() != null) {
            info.signDate = sig.getSignDate().getTime();
        }

        int[] byteRange = sig.getByteRange();
        info.coversWholeFile = byteRange != null && byteRange.length == 4
                && byteRange[0] == 0 && byteRange[2] + byteRange[3] == pdfBytes.length;

        byte[] contents;
        byte[] signedContent;
        try {
            contents = sig.getContents(pdfBytes);
            signedContent = sig.getSignedContent(pdfBytes);
        } catch (Exception e) {
            info.error = "解析签名字典失败: " + e.getMessage();
            return info;
        }
        info.signatureLength = contents == null ? 0 : contents.length;
        info.contentLength = signedContent == null ? 0 : signedContent.length;
        if (contents == null || contents.length == 0) {
            info.error = "签名值为空（占位签名域，尚未签署）";
            return info;
        }

        try {
            CMSSignedData cms = new CMSSignedData(new CMSProcessableByteArray(signedContent), contents);
            if (cms.getSignerInfos().getSigners().isEmpty()) {
                info.error = "CMS 里没有签名者信息";
                return info;
            }
            SignerInformation signer = cms.getSignerInfos().getSigners().iterator().next();
            info.digestAlgorithm = digestName(signer.getDigestAlgOID());
            info.signatureAlgorithm = signer.getEncryptionAlgOID();

            Collection<X509CertificateHolder> matches = cms.getCertificates().getMatches(signer.getSID());
            if (matches.isEmpty()) {
                info.error = "CMS 里没有携带签名者证书";
                return info;
            }
            X509CertificateHolder holder = matches.iterator().next();
            X509Certificate cert = new JcaX509CertificateConverter()
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME).getCertificate(holder);
            info.subject = cert.getSubjectX500Principal().getName();
            info.issuer = cert.getIssuerX500Principal().getName();
            info.certNotBefore = cert.getNotBefore();
            info.certNotAfter = cert.getNotAfter();
            info.serial = cert.getSerialNumber().toString(16).toUpperCase();
            if (info.signerName == null || info.signerName.isEmpty()) {
                info.signerName = PdfDigitalSignature.cnOf(cert);
            }

            try {
                info.integrityValid = signer.verify(new JcaSimpleSignerInfoVerifierBuilder()
                        .setProvider(BouncyCastleProvider.PROVIDER_NAME).build(cert));
            } catch (Exception e) {
                info.integrityValid = false;
                info.error = e.getClass().getSimpleName() + ": " + e.getMessage();
                return info;
            }
            if (!info.integrityValid) {
                info.error = "摘要与内容不匹配";
                return info;
            }
            info.trusted = chainTrusted(cert, cms.getCertificates().getMatches(null));
        } catch (Exception e) {
            info.integrityValid = false;
            info.error = "验签异常: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        return info;
    }

        /** 用 JDK 默认信任库校验证书链；自签证书会返回 false。 */
    private static boolean chainTrusted(X509Certificate leaf, Collection<X509CertificateHolder> holders) {
        try {
            List<X509Certificate> pool = new ArrayList<>();
            JcaX509CertificateConverter converter = new JcaX509CertificateConverter()
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME);
            for (X509CertificateHolder h : holders) {
                pool.add(converter.getCertificate(h));
            }
            if (pool.isEmpty()) {
                return false;
            }
            Set<TrustAnchor> anchors = new HashSet<>();
            java.security.KeyStore ks = java.security.KeyStore.getInstance(
                    java.security.KeyStore.getDefaultType());
            ks.load(null, null);
            javax.net.ssl.TrustManagerFactory tmf = javax.net.ssl.TrustManagerFactory
                    .getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            tmf.init((java.security.KeyStore) null);
            for (javax.net.ssl.TrustManager tm : tmf.getTrustManagers()) {
                if (tm instanceof javax.net.ssl.X509TrustManager) {
                    for (X509Certificate c : ((javax.net.ssl.X509TrustManager) tm).getAcceptedIssuers()) {
                        anchors.add(new TrustAnchor(c, null));
                    }
                }
            }
            if (anchors.isEmpty()) {
                return false;
            }
            X509CertSelector selector = new X509CertSelector();
            selector.setCertificate(leaf);
            PKIXBuilderParameters params = new PKIXBuilderParameters(anchors, selector);
            params.setRevocationEnabled(false);
            params.addCertStore(CertStore.getInstance("Collection",
                    new CollectionCertStoreParameters(pool)));
            CertPathBuilder.getInstance("PKIX").build(params);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String digestName(String oid) {
        if (oid == null) {
            return "?";
        }
        switch (oid) {
            case "1.3.14.3.2.26":
                return "SHA-1";
            case "2.16.840.1.101.3.4.2.1":
                return "SHA-256";
            case "2.16.840.1.101.3.4.2.2":
                return "SHA-384";
            case "2.16.840.1.101.3.4.2.3":
                return "SHA-512";
            case "1.2.156.10197.1.401":
                return "SM3";
            default:
                return oid;
        }
    }

        /** 便捷：把 CMS 里的证书全取出来（给调用方展示证书链）。 */
    static List<X509Certificate> certificatesOf(Path pdf) throws IOException {
        List<X509Certificate> result = new ArrayList<>();
        byte[] bytes = Files.readAllBytes(pdf);
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            JcaX509CertificateConverter converter = new JcaX509CertificateConverter()
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME);
            for (PDSignature sig : doc.getSignatureDictionaries()) {
                try {
                    CMSSignedData cms = new CMSSignedData(
                            new CMSProcessableByteArray(sig.getSignedContent(bytes)), sig.getContents(bytes));
                    for (X509CertificateHolder h : cms.getCertificates().getMatches(null)) {
                        result.add(converter.getCertificate(h));
                    }
                } catch (Exception ignore) {                }
            }
        }
        return result;
    }
}
