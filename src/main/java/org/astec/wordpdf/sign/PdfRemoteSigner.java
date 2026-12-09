/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.sign;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.List;

/**
 * <b>传 PDF 返 PDF</b>：把整份文件交给远程签名服务（第三方电子签章平台、签章服务器、 集团统一签署网关），拿回签好的 PDF，并当场验签。
 */
public final class PdfRemoteSigner {

    private static final Logger log = LoggerFactory.getLogger(PdfRemoteSigner.class);

    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};

    private PdfRemoteSigner() {
    }

    /**
     * 远程签名服务：输入整份 PDF 字节，返回签好的 PDF 字节。
     */
    @FunctionalInterface
    public interface PdfSignService {
        byte[] sign(byte[] pdf) throws Exception;
    }

        /** 签名结果：签好的文件字节 + 验签结论。 */
    public static final class Result {
        private final byte[] pdf;
        private final List<PdfSignatureVerifier.SignatureInfo> signatures;

        Result(byte[] pdf, List<PdfSignatureVerifier.SignatureInfo> signatures) {
            this.pdf = pdf;
            this.signatures = Collections.unmodifiableList(signatures);
        }

                /** 签好的 PDF 字节（可直接回传给前端或写盘）。 */
        public byte[] getPdf() {
            return pdf;
        }

                /** 文件大小（字节）。 */
        public int getSize() {
            return pdf.length;
        }

                /** 全部签名（通常 1 个；平台追加时间戳时可能更多）。 */
        public List<PdfSignatureVerifier.SignatureInfo> getSignatures() {
            return signatures;
        }

                /** 最后一个签名，通常是平台刚签的那一层。 */
        public PdfSignatureVerifier.SignatureInfo getLatest() {
            return signatures.isEmpty() ? null : signatures.get(signatures.size() - 1);
        }

                /** 一句话结论，例如 "有效（证书不受本机信任）"；无签名时返回 "未签名"。 */
        public String getVerdict() {
            PdfSignatureVerifier.SignatureInfo latest = getLatest();
            return latest == null ? "未签名" : latest.getVerdict();
        }

                /** 是否至少有一个内容完整的签名。 */
        public boolean isVerified() {
            for (PdfSignatureVerifier.SignatureInfo info : signatures) {
                if (info.isIntegrityValid()) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * 签名（文件版）：读入、交给服务、验签、写出。
     */
    public static Result sign(Path inputPdf, Path outputPdf, PdfSignService service) throws IOException {
        return sign(inputPdf, outputPdf, service, true);
    }

    /**
     * 签名（文件版）。
     *
     * @param requireSignature 返回的 PDF 必须带有效数字签名；false 时只告警（用于"平台只盖图片章"）
     */
    public static Result sign(Path inputPdf, Path outputPdf, PdfSignService service,
                              boolean requireSignature) throws IOException {
        if (inputPdf == null || !Files.isRegularFile(inputPdf)) {
            throw new IOException("待签名的 PDF 不存在: " + inputPdf);
        }
        if (outputPdf == null) {
            throw new IllegalArgumentException("输出路径不能为 null");
        }
        byte[] input = Files.readAllBytes(inputPdf);
        Result result = sign(input, service, requireSignature);

        Path parent = outputPdf.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        boolean inPlace = inputPdf.toAbsolutePath().normalize()
                .equals(outputPdf.toAbsolutePath().normalize());
        if (!inPlace) {
            Files.write(outputPdf, result.getPdf());
            return result;
        }
        Path tmp = Files.createTempFile("pdf-remote-signed-", ".pdf");
        try {
            Files.write(tmp, result.getPdf());
            Files.move(tmp, outputPdf, StandardCopyOption.REPLACE_EXISTING);
            tmp = null;
        } finally {
            if (tmp != null) {
                Files.deleteIfExists(tmp);
            }
        }
        return result;
    }

        /** 签名（内存版）：不落盘，适合 Web 接口里"上传 → 代签 → 直接返回"。 */
    public static Result sign(byte[] inputPdf, PdfSignService service) throws IOException {
        return sign(inputPdf, service, true);
    }

        /** 签名（内存版）。 */
    public static Result sign(byte[] inputPdf, PdfSignService service,
                              boolean requireSignature) throws IOException {
        if (inputPdf == null || inputPdf.length == 0) {
            throw new IllegalArgumentException("待签名的 PDF 内容为空");
        }
        if (service == null) {
            throw new IllegalArgumentException("签名服务不能为 null");
        }
        if (!isPdf(inputPdf)) {
            throw new IOException("输入内容不是 PDF（缺少 %PDF- 文件头）");
        }

        byte[] signed;
        long start = System.currentTimeMillis();
        try {
            signed = service.sign(inputPdf);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("调用远程签名服务失败: " + e.getMessage(), e);
        }
        log.debug("远程签名服务返回 {} bytes，耗时 {} ms",
                signed == null ? 0 : signed.length, System.currentTimeMillis() - start);

        if (signed == null || signed.length == 0) {
            throw new IOException("远程签名服务返回了空内容（可能被平台拒绝，检查用印权限/模板/证书）");
        }
        if (!isPdf(signed)) {
            throw new IOException("远程签名服务返回的不是 PDF（缺 %PDF- 文件头），"
                    + "常见原因：接口把错误信息当文件返回、返回了下载链接、或返回了 JSON");
        }
        if (java.util.Arrays.equals(signed, inputPdf)) {
            throw new IOException("远程签名服务原样返回了输入文件，说明它没有做任何签署");
        }

        List<PdfSignatureVerifier.SignatureInfo> signatures;
        try {
            signatures = PdfSignatureVerifier.verify(signed);
        } catch (IOException e) {
            throw new IOException("返回的 PDF 无法解析，验签失败: " + e.getMessage(), e);
        }
        if (signatures.isEmpty()) {
            if (requireSignature) {
                throw new IOException("远程签名服务返回的 PDF 里没有数字签名——它可能只盖了图片章。"
                        + "若确实只做视觉盖章，调用 sign(in, out, service, false)");
            }
            log.warn("远程签名服务返回的 PDF 没有数字签名（按调用方要求不校验）");
            return new Result(signed, signatures);
        }

        PdfSignatureVerifier.SignatureInfo latest = signatures.get(signatures.size() - 1);
        if (!latest.isIntegrityValid()) {
            throw new IOException("远程签名服务返回的 PDF 验签失败（内容与签名值不符，可能被中间环节改动）: "
                    + latest.getError());
        }
        return new Result(signed, signatures);
    }

        /** 便宜的 PDF 头检测，避免把 HTML 错误页写进 .pdf。 */
    static boolean isPdf(byte[] bytes) {
        if (bytes == null || bytes.length < PDF_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < PDF_MAGIC.length; i++) {
            if (bytes[i] != PDF_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }
}
