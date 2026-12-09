/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.sign;

import org.astec.wordpdf.pdf.PdfTextLocator;
import org.astec.wordpdf.stamp.PdfSeal;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.visible.PDVisibleSigProperties;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.visible.PDVisibleSignDesigner;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.Key;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Enumeration;
import java.util.List;

/**
 * PDF <b>数字签名</b>（PKI / PAdES），与 {@link PdfSeal} 的"图片章"是两件不同的事。
 */
public final class PdfDigitalSignature {

    private static final Logger log = LoggerFactory.getLogger(PdfDigitalSignature.class);

        /** BouncyCastle 只需注册一次。 */
    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            try {
                Security.addProvider(new BouncyCastleProvider());
            } catch (SecurityException e) {
                log.debug("无法注册 BouncyCastle Provider（可能被安全策略限制）: {}", e.getMessage());
            }
        }
    }

    /**
     * 外部签名回调：把"待签名的 PDF 字节"交给签名方，拿回 CMS/PKCS#7 签名值。
     */
    @FunctionalInterface
    public interface CmsProvider {
        byte[] sign(byte[] content) throws Exception;
    }

    /**
     * 外部签名回调（带摘要算法）：传内容 + 摘要算法 → 返回 CMS。
     */
    @FunctionalInterface
    public interface ContentCmsSigner {
        /**
         * @param content         待签内容（PDF ByteRange 覆盖的字节）
         * @param digestAlgorithm 建议的摘要算法，如 {@code SHA-256} / {@code SHA-384} / {@code SM3}
         */
        byte[] sign(byte[] content, String digestAlgorithm) throws Exception;
    }


    private PrivateKey privateKey;
    private X509Certificate[] certificateChain;
    private CmsProvider externalProvider;
    private ContentCmsSigner contentCmsSigner;


    private String name;
    private String reason;
    private String location;
    private String contactInfo;
    private Calendar signDate;
    private String signatureAlgorithm;
    private String digestAlgorithm;
    private boolean pades;
    private int preferredSize;


    private Path visibleImage;
    private int pageIndex = -1;
    private Float rectX;
    private Float rectY;
    private Float rectWidth;
    private Float rectHeight;
    private String anchorText;
    private int anchorOccurrence = 1;
    private PdfSeal.Placement anchorPlacement = PdfSeal.Placement.RIGHT;
    private float anchorGap = 8f;

    private PdfDigitalSignature() {
    }


        /** 用 PKCS#12 / PFX 证书文件签名（.p12/.pfx，密码同时用于打开文件和私钥）。 */
    public static PdfDigitalSignature ofPkcs12(Path p12, String password) throws IOException {
        return ofPkcs12(p12, password == null ? new char[0] : password.toCharArray());
    }

        /** 用 PKCS#12 / PFX 证书文件签名。 */
    public static PdfDigitalSignature ofPkcs12(Path p12, char[] password) throws IOException {
        if (p12 == null || !Files.isRegularFile(p12)) {
            throw new IOException("证书文件不存在: " + p12);
        }
        try (InputStream in = Files.newInputStream(p12)) {
            return ofPkcs12(in, password);
        }
    }

        /** 用 PKCS#12 / PFX 证书流签名（适合从配置中心/密钥管理服务读取）。 */
    public static PdfDigitalSignature ofPkcs12(InputStream p12, char[] password) throws IOException {
        if (p12 == null) {
            throw new IllegalArgumentException("证书流不能为 null");
        }
        char[] pwd = password == null ? new char[0] : password;
        KeyStore ks;
        try {
            ks = KeyStore.getInstance("PKCS12");
            ks.load(p12, pwd);
        } catch (Exception e) {
            throw new IOException("读取 PKCS#12 失败（密码错误或文件不是 .p12/.pfx）: " + e.getMessage(), e);
        }
        return ofKeyStore(ks, null, pwd);
    }

        /** 用 KeyStore 里的第一个私钥条目签名（密码同时作为 keyPassword）。 */
    public static PdfDigitalSignature ofKeyStore(KeyStore keyStore, char[] password) throws IOException {
        return ofKeyStore(keyStore, null, password);
    }

    /**
     * 用 KeyStore 里指定别名的私钥签名。
     *
     * @param alias      私钥别名，null 表示自动找第一个带私钥的条目
     * @param keyPassword 私钥密码，null 视为空密码
     */
    public static PdfDigitalSignature ofKeyStore(KeyStore keyStore, String alias, char[] password)
            throws IOException {
        if (keyStore == null) {
            throw new IllegalArgumentException("KeyStore 不能为 null");
        }
        char[] pwd = password == null ? new char[0] : password;
        try {
            String use = alias;
            if (use == null) {
                Enumeration<String> aliases = keyStore.aliases();
                while (aliases.hasMoreElements()) {
                    String a = aliases.nextElement();
                    if (keyStore.isKeyEntry(a)) {
                        use = a;
                        break;
                    }
                }
            }
            if (use == null) {
                throw new IOException("KeyStore 里没有带私钥的条目");
            }
            Key key = keyStore.getKey(use, pwd);
            if (!(key instanceof PrivateKey)) {
                throw new IOException("别名「" + use + "」不是私钥条目");
            }
            Certificate[] chain = keyStore.getCertificateChain(use);
            if (chain == null || chain.length == 0) {
                Certificate cert = keyStore.getCertificate(use);
                if (cert == null) {
                    throw new IOException("别名「" + use + "」没有配套证书，无法做数字签名");
                }
                chain = new Certificate[]{cert};
            }
            X509Certificate[] x509 = new X509Certificate[chain.length];
            for (int i = 0; i < chain.length; i++) {
                if (!(chain[i] instanceof X509Certificate)) {
                    throw new IOException("证书链第 " + (i + 1) + " 个不是 X.509 证书");
                }
                x509[i] = (X509Certificate) chain[i];
            }
            PdfDigitalSignature sig = new PdfDigitalSignature();
            sig.privateKey = (PrivateKey) key;
            sig.certificateChain = x509;
            return sig;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("读取 KeyStore 私钥失败: " + e.getMessage(), e);
        }
    }

    /**
     * 用外部签名服务签名（第三方平台 / USBKey / HSM）。
     */
    public static PdfDigitalSignature ofExternal(CmsProvider provider) {
        if (provider == null) {
            throw new IllegalArgumentException("CmsProvider 不能为 null");
        }
        PdfDigitalSignature sig = new PdfDigitalSignature();
        sig.externalProvider = provider;
        return sig;
    }

    /**
     * 用外部签名服务签名，回调里能拿到"建议的摘要算法"。
     */
    public static PdfDigitalSignature ofContentCms(ContentCmsSigner signer) {
        if (signer == null) {
            throw new IllegalArgumentException("ContentCmsSigner 不能为 null");
        }
        PdfDigitalSignature sig = new PdfDigitalSignature();
        sig.contentCmsSigner = signer;
        return sig;
    }

    /**
     * 用<b>现场生成的自签证书</b>签名，适合本地联调、演示、自动化测试。
     */
    public static PdfDigitalSignature ofSelfSigned(String commonName) throws IOException {
        log.warn("使用临时自签证书（CN={}），仅适用于开发/演示：Adobe 会显示\"签名有效性未知\"",
                commonName == null ? "Self-Signed" : commonName);
        KeyStore ks = PdfSelfSignedCertificate.newKeyStore(
                PdfSelfSignedCertificate.DEFAULT_PASSWORD, commonName, "Self-Signed Demo", 10);
        return ofKeyStore(ks, null, PdfSelfSignedCertificate.DEFAULT_PASSWORD);
    }


        /** 签名面板里显示的签署人；默认取证书 CN。 */
    public PdfDigitalSignature setName(String name) {
        this.name = name;
        return this;
    }

        /** 签名原因，例如"承运人确认""合同审批"。 */
    public PdfDigitalSignature setReason(String reason) {
        this.reason = reason;
        return this;
    }

        /** 签署地点。 */
    public PdfDigitalSignature setLocation(String location) {
        this.location = location;
        return this;
    }

        /** 联系方式（邮箱/电话）。 */
    public PdfDigitalSignature setContactInfo(String contactInfo) {
        this.contactInfo = contactInfo;
        return this;
    }

        /** 签名时间，默认取当前时间。做"补签"时可指定历史时间。 */
    public PdfDigitalSignature setSignDate(Calendar signDate) {
        this.signDate = signDate;
        return this;
    }

    /**
     * 指定签名算法，默认按私钥类型推断：RSA→{@code SHA256withRSA}、 EC→{@code SHA256withECDSA}。
     */
    public PdfDigitalSignature setSignatureAlgorithm(String algorithm) {
        this.signatureAlgorithm = algorithm;
        return this;
    }

    /**
     * 摘要算法名（{@code SHA-256} / {@code SHA-384} / {@code SHA-512} / {@code SM3}）， 只影响交给外部签名服务的那个参数；本地签名时摘要算法由签名算法决定。
     */
    public PdfDigitalSignature setDigestAlgorithm(String algorithm) {
        this.digestAlgorithm = algorithm;
        return this;
    }

        /** 当前实际使用的摘要算法名，会传给 {@link ContentCmsSigner}。 */
    public String getDigestAlgorithm() {
        return resolveDigestAlgorithm();
    }

    /**
     * 使用 PAdES 子过滤器（{@code ETSI.
     */
    public PdfDigitalSignature usePAdES() {
        this.pades = true;
        return this;
    }

    /**
     * 预留签名值空间（字节）。
     */
    public PdfDigitalSignature setPreferredSignatureSize(int bytes) {
        this.preferredSize = bytes;
        return this;
    }


    /**
     * 让签名可见，并指定外观图片（通常是印章 PNG 或手写签名图）。
     */
    public PdfDigitalSignature setVisibleImage(Path image) {
        this.visibleImage = image;
        return this;
    }

        /** 签名域所在页（<b>从 0 开始</b>）。默认最后一页。 */
    public PdfDigitalSignature setPage(int pageIndex) {
        if (pageIndex < 0) {
            throw new IllegalArgumentException("页码从 0 开始，不能为负: " + pageIndex);
        }
        this.pageIndex = pageIndex;
        return this;
    }

    /**
     * 签名域矩形，单位 pt，<b>原点在页面左下角</b>（与 {@link PdfSeal} 一致）。
     *
     * @param x      左边界
     * @param y      下边界
     * @param width  宽
     * @param height 高
     */
    public PdfDigitalSignature setRectangle(float x, float y, float width, float height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("签名域宽高必须大于 0");
        }
        this.rectX = x;
        this.rectY = y;
        this.rectWidth = width;
        this.rectHeight = height;
        return this;
    }

        /** 只指定签名域大小（宽、高，pt），位置仍按默认或锚定文字计算。 */
    public PdfDigitalSignature setSize(float width, float height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("签名域宽高必须大于 0");
        }
        this.rectWidth = width;
        this.rectHeight = height;
        return this;
    }

    /**
     * 按 PDF 里的文字锚定：在出现 {@code keyword} 的位置旁边放签名域。
     */
    public PdfDigitalSignature anchorByText(String keyword) {
        this.anchorText = keyword;
        return this;
    }

        /** 关键词在一页里出现多次时，用第几次（正数从前往后，-1 表示最后一次）。 */
    public PdfDigitalSignature setAnchorOccurrence(int occurrence) {
        if (occurrence == 0) {
            throw new IllegalArgumentException("出现序号不能为 0（正数从前往后，负数从后往前）");
        }
        this.anchorOccurrence = occurrence;
        return this;
    }

        /** 签名域相对锚定文字的位置，默认 {@link PdfSeal.Placement#RIGHT}。 */
    public PdfDigitalSignature setAnchorPlacement(PdfSeal.Placement placement) {
        if (placement != null) {
            this.anchorPlacement = placement;
        }
        return this;
    }

        /** 签名域与锚定文字之间的间隙（pt），默认 8。 */
    public PdfDigitalSignature setAnchorGap(float gap) {
        this.anchorGap = gap;
        return this;
    }

        /** 配置的签署人名称（没设 name 时取证书 CN）。 */
    public String getSignerName() {
        if (name != null && !name.isEmpty()) {
            return name;
        }
        if (certificateChain != null && certificateChain.length > 0) {
            return cnOf(certificateChain[0]);
        }
        return null;
    }

        /** 是否配置为可见签名。 */
    public boolean isVisible() {
        return visibleImage != null;
    }


        /** 对已有 PDF 文件签名，输出到新文件（输入输出可以是同一个文件）。 */
    public void sign(Path inputPdf, Path outputPdf) throws IOException {
        if (inputPdf == null || !Files.isRegularFile(inputPdf)) {
            throw new IOException("待签名的 PDF 不存在: " + inputPdf);
        }
        if (outputPdf == null) {
            throw new IllegalArgumentException("输出路径不能为 null");
        }
        Path parent = outputPdf.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        boolean inPlace = inputPdf.toAbsolutePath().normalize()
                .equals(outputPdf.toAbsolutePath().normalize());
        if (!inPlace) {
            try (InputStream in = Files.newInputStream(inputPdf)) {
                sign(in, Files.newOutputStream(outputPdf));
            }
            return;
        }

        Path tmp = Files.createTempFile("pdf-signed-", ".pdf");
        try {
            try (InputStream in = Files.newInputStream(inputPdf)) {
                sign(in, Files.newOutputStream(tmp));
            }
            Files.move(tmp, outputPdf, StandardCopyOption.REPLACE_EXISTING);
            tmp = null;
        } finally {
            if (tmp != null) {
                Files.deleteIfExists(tmp);
            }
        }
    }

        /** 对已有 PDF 文件签名，直接写到输出流（适合 Web 接口返回）。 */
    public void sign(Path inputPdf, OutputStream outputPdf) throws IOException {
        if (inputPdf == null || !Files.isRegularFile(inputPdf)) {
            throw new IOException("待签名的 PDF 不存在: " + inputPdf);
        }
        try (InputStream in = Files.newInputStream(inputPdf)) {
            sign(in, outputPdf);
        }
    }

    /**
     * 流式签名。
     */
    public void sign(InputStream inputPdf, OutputStream outputPdf) throws IOException {
        if (inputPdf == null || outputPdf == null) {
            throw new IllegalArgumentException("输入流与输出流都不能为 null");
        }
        Path tmp = Files.createTempFile("pdf-to-sign-", ".pdf");
        try {
            Files.copy(inputPdf, tmp, StandardCopyOption.REPLACE_EXISTING);
            try (PDDocument doc = Loader.loadPDF(tmp.toFile())) {
                sign(doc, outputPdf);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * 对已打开、且尚未保存过签名的文档签名并做增量保存。
     */
    public void sign(PDDocument doc, OutputStream outputPdf) throws IOException {
        if (doc == null || outputPdf == null) {
            throw new IllegalArgumentException("文档与输出流都不能为 null");
        }
        if (!doc.getSignatureDictionaries().isEmpty()) {
            log.warn("该 PDF 已有 {} 个数字签名，本次是追加签署；注意先前的签名不会因此失效，"
                    + "但签署时间与证书要看最新那一层", doc.getSignatureDictionaries().size());
        }
        if (doc.getNumberOfPages() == 0) {
            throw new IOException("空文档不能签名");
        }

        PDSignature signature = buildSignatureDictionary();
        SignatureOptions options = new SignatureOptions();
        InputStream visualTemplate = null;
        try {
            if (isVisible()) {
                visualTemplate = buildVisibleTemplate(doc, options);
            }
            if (preferredSize > 0) {
                options.setPreferredSignatureSize(preferredSize);
            }
            doc.addSignature(signature, this::cmsBytes, options);
            doc.saveIncremental(outputPdf);
            outputPdf.flush();
        } finally {
            if (visualTemplate != null) {
                try {
                    visualTemplate.close();
                } catch (IOException ignore) {                }
            }
            options.close();
        }
    }


    private PDSignature buildSignatureDictionary() {
        PDSignature sig = new PDSignature();
        sig.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
        sig.setSubFilter(pades ? PDSignature.SUBFILTER_ETSI_CADES_DETACHED
                : PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
        String signer = getSignerName();
        if (signer != null) {
            sig.setName(signer);
        }
        if (reason != null) {
            sig.setReason(reason);
        }
        if (location != null) {
            sig.setLocation(location);
        }
        if (contactInfo != null) {
            sig.setContactInfo(contactInfo);
        }
        sig.setSignDate(signDate != null ? signDate : Calendar.getInstance());
        return sig;
    }

        /** PDFBox 的 {@link org.apache.pdfbox.pdmodel.interactive.digitalsignature.SignatureInterface} 适配。 */
    private byte[] cmsBytes(InputStream content) throws IOException {
        byte[] data;
        try {
            data = content.readAllBytes();
        } catch (IOException e) {
            throw new IOException("读取待签名内容失败: " + e.getMessage(), e);
        }
        return buildCms(data);
    }

    private byte[] buildCms(byte[] content) throws IOException {
        if (contentCmsSigner != null) {
            String digest = resolveDigestAlgorithm();
            try {
                byte[] cms = contentCmsSigner.sign(content, digest);
                if (cms == null || cms.length == 0) {
                    throw new IOException("外部签名服务返回了空的签名值");
                }
                return cms;
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("外部签名服务失败: " + e.getMessage(), e);
            }
        }
        if (externalProvider != null) {
            try {
                byte[] cms = externalProvider.sign(content);
                if (cms == null || cms.length == 0) {
                    throw new IOException("外部签名服务返回了空的签名值");
                }
                return cms;
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("外部签名服务失败: " + e.getMessage(), e);
            }
        }
        if (privateKey == null || certificateChain == null || certificateChain.length == 0) {
            throw new IOException("没有可用的私钥/证书，无法签名");
        }
        String algorithm = signatureAlgorithm != null
                ? signatureAlgorithm : defaultAlgorithm(privateKey);
        try {
            CMSSignedDataGenerator generator = new CMSSignedDataGenerator();
            ContentSigner signer = new JcaContentSignerBuilder(algorithm)
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .build(privateKey);
            generator.addSignerInfoGenerator(new JcaSignerInfoGeneratorBuilder(
                    new JcaDigestCalculatorProviderBuilder()
                            .setProvider(BouncyCastleProvider.PROVIDER_NAME).build())
                    .build(signer, certificateChain[0]));
            generator.addCertificates(new JcaCertStore(Arrays.asList(certificateChain)));
            CMSSignedData signed = generator.generate(new CMSProcessableByteArray(content), false);
            return signed.getEncoded();
        } catch (Exception e) {
            throw new IOException("生成数字签名失败（算法 " + algorithm + "）: " + e.getMessage(), e);
        }
    }

        /** 摘要算法名：显式设置优先，否则按签名算法推断。 */
    private String resolveDigestAlgorithm() {
        if (digestAlgorithm != null && !digestAlgorithm.trim().isEmpty()) {
            return digestAlgorithm.trim();
        }
        String alg = signatureAlgorithm;
        if (alg == null && privateKey != null) {
            alg = defaultAlgorithm(privateKey);
        }
        String upper = alg == null ? "" : alg.toUpperCase().replace("-", "");
        if (upper.contains("SM3")) {
            return "SM3";
        }
        if (upper.contains("SHA512")) {
            return "SHA-512";
        }
        if (upper.contains("SHA384")) {
            return "SHA-384";
        }
        if (upper.contains("SHA1")) {
            return "SHA-1";
        }
        return "SHA-256";
    }

    private static String defaultAlgorithm(PrivateKey key) {        String alg = key.getAlgorithm();
        if (alg == null) {
            return "SHA256withRSA";
        }
        String upper = alg.toUpperCase();
        if (upper.contains("SM2")) {
            return "SM3withSM2";
        }
        if (upper.contains("EC") || upper.contains("ECDSA")) {
            return "SHA256withECDSA";
        }
        if (upper.contains("DSA")) {
            return "SHA256withDSA";
        }
        return "SHA256withRSA";
    }

        /** 构建可见签名外观，返回外观模板流（调用方负责关闭）。 */
    private InputStream buildVisibleTemplate(PDDocument doc, SignatureOptions options) throws IOException {
        if (visibleImage == null || !Files.isRegularFile(visibleImage)) {
            throw new IOException("可见签名需要印章/签名图，但文件不存在: " + visibleImage);
        }
        int page = resolvePage(doc);
        float[] rect = resolveRectangle(doc, page);

        PDVisibleSignDesigner designer;
        InputStream imageStream = Files.newInputStream(visibleImage);
        try {


            designer = new PDVisibleSignDesigner(doc, imageStream, page + 1);
        } finally {
            imageStream.close();
        }

        PDPage target = doc.getPage(page);
        float pageHeight = target.getMediaBox().getHeight();
        float designerY = pageHeight - rect[1] - rect[3];
        designer.coordinates(rect[0], designerY)
                .width(rect[2])
                .height(rect[3])
                .signatureFieldName("Signature-" + System.currentTimeMillis());

        PDVisibleSigProperties props = new PDVisibleSigProperties();
        props.signerName(getSignerName() == null ? "" : getSignerName());
        if (location != null) {
            props.signerLocation(location);
        }
        if (reason != null) {
            props.signatureReason(reason);
        }
        props.page(page)
                .preferredSize(0)
                .visualSignEnabled(true)
                .setPdVisibleSignature(designer);
        props.buildSignature();

        options.setVisualSignature(props);


        options.setPage(page);
        log.debug("可见签名域: 第 {} 页 rect=[{}, {}, {}, {}]",
                page + 1, rect[0], rect[1], rect[2], rect[3]);
        return props.getVisibleSignature();
    }

        /** 解析签名域所在页：显式 page > 锚定文字命中页 > 最后一页。 */
    private int resolvePage(PDDocument doc) throws IOException {
        if (rectX != null && pageIndex >= 0) {
            return clampPage(doc, pageIndex);
        }
        if (anchorText != null) {
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                if (PdfTextLocator.findAll(doc, i, anchorText).size() >= Math.abs(anchorOccurrence)) {
                    return i;
                }
            }
            throw new IOException("PDF 里找不到锚定文字「" + anchorText + "」，无法确定签名位置。"
                    + "可改用 setPage/setRectangle，或检查文字是否被转成了图片");
        }
        return pageIndex >= 0 ? clampPage(doc, pageIndex) : doc.getNumberOfPages() - 1;
    }

    private static int clampPage(PDDocument doc, int pageIndex) {
        return Math.min(Math.max(pageIndex, 0), doc.getNumberOfPages() - 1);
    }

    /**
     * 解析签名域矩形（左下原点）。
     *
     * @return {x, y, width, height}
     */
    private float[] resolveRectangle(PDDocument doc, int page) throws IOException {
        PDPage pdPage = doc.getPage(page);
        PDRectangle box = pdPage.getMediaBox();
        float pageWidth = box.getWidth();
        float pageHeight = box.getHeight();
        float width = rectWidth != null ? rectWidth : 120f;
        float height = rectHeight != null ? rectHeight : 120f;

        float x;
        float y;
        if (rectX != null && rectY != null) {
            x = rectX;
            y = rectY;
        } else if (anchorText != null) {
            List<PdfTextLocator.Box> hits = PdfTextLocator.findAll(doc, page, anchorText);
            PdfTextLocator.Box b = pick(hits, anchorOccurrence);
            if (b == null) {
                throw new IOException("PDF 第 " + (page + 1) + " 页找不到锚定文字「" + anchorText + "」");
            }
            switch (anchorPlacement) {
                case RIGHT:
                    x = b.right + anchorGap;
                    y = (b.top + b.bottom) / 2f - height / 2f;
                    break;
                case LEFT:
                    x = b.left - anchorGap - width;
                    y = (b.top + b.bottom) / 2f - height / 2f;
                    break;
                case ABOVE:
                    x = (b.left + b.right) / 2f - width / 2f;
                    y = b.top + anchorGap;
                    break;
                case BELOW:
                    x = (b.left + b.right) / 2f - width / 2f;
                    y = b.bottom - anchorGap - height;
                    break;
                default:
                    x = b.left + (b.right - b.left - width) / 2f;
                    y = (b.top + b.bottom) / 2f - height / 2f;
                    break;
            }
        } else {

            x = pageWidth - width - 56f;
            y = 56f;
        }

        x = Math.max(0f, Math.min(x, Math.max(0f, pageWidth - width)));
        y = Math.max(0f, Math.min(y, Math.max(0f, pageHeight - height)));
        return new float[]{x, y, width, height};
    }

    private static PdfTextLocator.Box pick(List<PdfTextLocator.Box> hits, int occurrence) {
        if (hits == null || hits.isEmpty()) {
            return null;
        }
        int index = occurrence > 0 ? occurrence - 1 : hits.size() + occurrence;
        if (index < 0 || index >= hits.size()) {
            return null;
        }
        return hits.get(index);
    }

        /** 取证书 Subject 里的 CN。 */
    static String cnOf(X509Certificate cert) {
        if (cert == null) {
            return null;
        }
        String dn = cert.getSubjectX500Principal().getName();
        for (String part : dn.split(",")) {
            String p = part.trim();
            if (p.regionMatches(true, 0, "CN=", 0, 3)) {
                return p.substring(3);
            }
        }
        return dn;
    }

    /**
     * 描述当前配置，便于日志排查。
     */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("PdfDigitalSignature{");
        if (contentCmsSigner != null) {
            sb.append("来源=外部签名服务（传内容返CMS）, 摘要=").append(resolveDigestAlgorithm());
        } else if (externalProvider != null) {
            sb.append("来源=外部签名服务");
        } else if (certificateChain != null && certificateChain.length > 0) {
            sb.append("签署人=").append(getSignerName())
                    .append(", 颁发者=").append(certificateChain[0].getIssuerX500Principal().getName())
                    .append(", 算法=").append(signatureAlgorithm != null ? signatureAlgorithm
                            : defaultAlgorithm(privateKey));
        } else {
            sb.append("未配置证书");
        }
        sb.append(isVisible() ? ", 可见=是" : ", 可见=否");
        return sb.append('}').toString();
    }

}
