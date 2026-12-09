/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.pdf;

import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.multipdf.PDFMergerUtility;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * PDF 合并工具（基于 Apache PDFBox，纯 Java，无需外部软件）。
 */
public final class PdfMerger {

    private PdfMerger() {}

    /**
     * 按给定顺序把多个 PDF 文件合并成一个 PDF。
     *
     * @param pdfFiles  待合并的 PDF（顺序即合并后的页序）
     * @param outputPdf 输出 PDF 路径
     */
    public static void merge(List<Path> pdfFiles, Path outputPdf) throws IOException {
        if (pdfFiles == null || pdfFiles.isEmpty()) {
            throw new IllegalArgumentException("待合并的 PDF 列表不能为空");
        }
        Path parent = outputPdf.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (OutputStream out = Files.newOutputStream(outputPdf)) {
            mergeToStream(pdfFiles, out);
        }
    }

        /** 可变参数版本，方便直接传多个路径。 */
    public static void merge(Path outputPdf, Path... pdfFiles) throws IOException {
        List<Path> list = new ArrayList<>();
        if (pdfFiles != null) {
            for (Path p : pdfFiles) {
                list.add(p);
            }
        }
        merge(list, outputPdf);
    }

    /**
     * 合并多个 PDF 文件，结果写到输出流（适合 Web 接口直接返回）。
     */
    public static void mergeToStream(List<Path> pdfFiles, OutputStream out) throws IOException {
        if (pdfFiles == null || pdfFiles.isEmpty()) {
            throw new IllegalArgumentException("待合并的 PDF 列表不能为空");
        }
        PDFMergerUtility merger = new PDFMergerUtility();
        for (Path pdf : pdfFiles) {
            if (!Files.isRegularFile(pdf)) {
                throw new IOException("待合并的 PDF 不存在: " + pdf);
            }
            merger.addSource(pdf.toFile());
        }
        merger.setDestinationStream(out);
        merger.mergeDocuments(MemoryUsageSetting.setupMainMemoryOnly().streamCache);
    }

    /**
     * 合并多个 PDF 输入流，返回合并后的字节数组。
     */
    public static byte[] mergeStreams(List<InputStream> pdfStreams) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        mergeStreams(pdfStreams, out);
        return out.toByteArray();
    }

        /** 合并多个 PDF 输入流，结果写到输出流。 */
    public static void mergeStreams(List<InputStream> pdfStreams, OutputStream out) throws IOException {
        if (pdfStreams == null || pdfStreams.isEmpty()) {
            throw new IllegalArgumentException("待合并的 PDF 流列表不能为空");
        }
        PDFMergerUtility merger = new PDFMergerUtility();
        for (InputStream in : pdfStreams) {

            merger.addSource(new RandomAccessReadBuffer(in.readAllBytes()));
        }
        merger.setDestinationStream(out);
        merger.mergeDocuments(MemoryUsageSetting.setupMainMemoryOnly().streamCache);
    }
}
