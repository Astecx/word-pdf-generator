/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.stamp;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 给 PDF 叠加水印 / 电子印章（图片印章）。
 */
public final class PdfStamper {

    private PdfStamper() {
    }

        /** 对已有 PDF 文件叠加，写出到 {@code outputPdf}（可与输入相同）。 */
    public static void stamp(Path inputPdf, Path outputPdf, PdfWatermark watermark, PdfSeal... seals)
            throws IOException {
        if (inputPdf == null || !Files.isRegularFile(inputPdf)) {
            throw new IOException("待处理的 PDF 不存在: " + inputPdf);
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
        Path target = outputPdf;
        Path tmp = null;
        if (inPlace) {

            tmp = Files.createTempFile("pdf-stamp-", ".pdf");
            target = tmp;
        }
        try {
            try (PDDocument doc = Loader.loadPDF(inputPdf.toFile())) {
                apply(doc, watermark, seals);
                doc.save(target.toFile());
            }
            if (tmp != null) {
                Files.move(tmp, outputPdf, StandardCopyOption.REPLACE_EXISTING);
                tmp = null;
            }
        } finally {
            if (tmp != null) {
                Files.deleteIfExists(tmp);
            }
        }
    }

        /** 流式叠加，适合 Web 接口直接返回。 */
    public static void stamp(InputStream inputPdf, OutputStream outputPdf,
                             PdfWatermark watermark, PdfSeal... seals) throws IOException {
        try (PDDocument doc = Loader.loadPDF(inputPdf.readAllBytes())) {
            apply(doc, watermark, seals);
            doc.save(outputPdf);
        }
    }

        /** 直接作用于已打开的文档（调用方自己负责 save）。 */
    public static void stamp(PDDocument doc, PdfWatermark watermark, PdfSeal... seals) throws IOException {
        apply(doc, watermark, seals);
    }

        /** 列表版本，供 {@code WordToPdfGenerator} 复用内部集合。 */
    public static void apply(PDDocument doc, PdfWatermark watermark, List<PdfSeal> seals) throws IOException {


        List<PDSignature> signed = doc.getSignatureDictionaries();
        if (!signed.isEmpty()) {
            throw new IllegalStateException("该 PDF 已含 " + signed.size() + " 个数字签名，"
                    + "再叠加水印/印章会让签名失效（验签将返回失败）。"
                    + "正确顺序是：先加水印和图片章，最后再做数字签名（见 PdfDigitalSignature）。");
        }
        if (watermark != null) {
            watermark.apply(doc);
        }
        if (seals != null) {
            for (PdfSeal seal : seals) {
                if (seal != null) {
                    seal.apply(doc);
                }
            }
        }
    }

    private static void apply(PDDocument doc, PdfWatermark watermark, PdfSeal... seals)
            throws IOException {
        List<PdfSeal> list = seals == null || seals.length == 0
                ? Collections.<PdfSeal>emptyList() : new ArrayList<>(Arrays.asList(seals));
        apply(doc, watermark, list);
    }
}
