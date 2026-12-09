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
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 在 PDF 里预留一个<b>空的签名域</b>（signature field），交给别人来签。
 */
public final class PdfSignatureField {

    private PdfSignatureField() {
    }

    /**
     * 预留签名域。
     *
     * @param inputPdf  输入 PDF（必须未签名）
     * @param outputPdf 输出 PDF（可与输入相同）
     * @param pageIndex 页码，<b>从 0 开始</b>
     * @param x         左边界（pt，原点左下角）
     * @param y         下边界
     * @param width     宽
     * @param height    高
     * @param fieldName 域名（阅读器/平台里显示的标识），null 自动生成
     */
    public static void create(Path inputPdf, Path outputPdf, int pageIndex,
                              float x, float y, float width, float height, String fieldName)
            throws IOException {
        if (inputPdf == null || !Files.isRegularFile(inputPdf)) {
            throw new IOException("待处理的 PDF 不存在: " + inputPdf);
        }
        if (outputPdf == null) {
            throw new IllegalArgumentException("输出路径不能为 null");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("签名域宽高必须大于 0");
        }
        Path parent = outputPdf.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (PDDocument doc = Loader.loadPDF(inputPdf.toFile())) {
            create(doc, pageIndex, x, y, width, height, fieldName);
            doc.save(outputPdf.toFile());
        }
    }

        /** 直接作用于已打开的文档（调用方自己 save）。 */
    public static void create(PDDocument doc, int pageIndex,
                              float x, float y, float width, float height, String fieldName)
            throws IOException {
        if (doc == null) {
            throw new IllegalArgumentException("文档不能为 null");
        }
        if (PdfSignatureVerifier.isSigned(doc)) {
            throw new IllegalStateException("该 PDF 已含数字签名，新增签名域会使原签名失效。"
                    + "请在签署前预留签名域。");
        }
        if (pageIndex < 0 || pageIndex >= doc.getNumberOfPages()) {
            throw new IllegalArgumentException("页码越界: " + pageIndex
                    + "（共 " + doc.getNumberOfPages() + " 页，页码从 0 开始）");
        }

        PDAcroForm acroForm = doc.getDocumentCatalog().getAcroForm();
        if (acroForm == null) {
            acroForm = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(acroForm);
        }

        String name = fieldName;
        if (name == null || name.trim().isEmpty()) {
            name = uniqueFieldName(acroForm, "Signature");
        } else if (acroForm.getField(name) != null) {
            throw new IllegalArgumentException("同名签名域已存在: " + name);
        }

        PDSignatureField field = new PDSignatureField(acroForm);
        field.setPartialName(name);

        PDAnnotationWidget widget = field.getWidgets().get(0);
        widget.setRectangle(new PDRectangle(x, y, width, height));
        PDPage page = doc.getPage(pageIndex);
        widget.setPage(page);
        page.getAnnotations().add(widget);

        acroForm.getFields().add(field);
        acroForm.setSignaturesExist(true);
        acroForm.setAppendOnly(true);
    }

    /**
     * 按 PDF 里的文字锚定，预留签名域（哪一页出现该文字就放哪一页）。
     *
     * @param keyword  锚定文字（忽略空白与大小写）
     * @param placement 相对文字的位置
     * @param width     宽（pt）
     * @param height    高（pt）
     * @param fieldName 域名，null 自动生成
     */
    public static void createByText(Path inputPdf, Path outputPdf, String keyword,
                                    PdfSeal.Placement placement, float width, float height,
                                    String fieldName) throws IOException {
        createByText(inputPdf, outputPdf, keyword, 1, placement, width, height, fieldName);
    }

    /**
     * 按文字锚定预留签名域，并指定用第几次出现。
     *
     * @param occurrence 正数从前往后、负数从后往前（同一句话在页面里出现多次时用）
     */
    public static void createByText(Path inputPdf, Path outputPdf, String keyword, int occurrence,
                                    PdfSeal.Placement placement, float width, float height,
                                    String fieldName) throws IOException {
        if (inputPdf == null || !Files.isRegularFile(inputPdf)) {
            throw new IOException("待处理的 PDF 不存在: " + inputPdf);
        }
        if (keyword == null || keyword.trim().isEmpty()) {
            throw new IllegalArgumentException("锚定文字不能为空");
        }
        if (occurrence == 0) {
            throw new IllegalArgumentException("出现序号不能为 0（正数从前往后，负数从后往前）");
        }
        if (outputPdf == null) {
            throw new IllegalArgumentException("输出路径不能为 null");
        }
        Path parent = outputPdf.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (PDDocument doc = Loader.loadPDF(inputPdf.toFile())) {
            int need = Math.abs(occurrence);
            int page = -1;
            PdfTextLocator.Box box = null;
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                List<PdfTextLocator.Box> hits = PdfTextLocator.findAll(doc, i, keyword);
                if (hits.size() >= need) {
                    page = i;
                    box = hits.get(occurrence > 0 ? occurrence - 1 : hits.size() + occurrence);
                    break;
                }
            }
            if (box == null) {
                throw new IOException("PDF 里找不到锚定文字「" + keyword + "」（第 " + occurrence + " 次出现），"
                        + "无法确定签名域位置；可改用 create(...) 直接给坐标");
            }
            float[] rect = rectNear(box, placement, width, height,
                    doc.getPage(page).getMediaBox().getWidth(),
                    doc.getPage(page).getMediaBox().getHeight());
            create(doc, page, rect[0], rect[1], width, height, fieldName);
            doc.save(outputPdf.toFile());
        }
    }

        /** 按锚定框算签名域左下角坐标，并把域夹在页面内。 */
    private static float[] rectNear(PdfTextLocator.Box box, PdfSeal.Placement placement,
                                    float width, float height,
                                    float pageWidth, float pageHeight) {
        final float gap = 8f;
        PdfSeal.Placement use = placement == null ? PdfSeal.Placement.RIGHT : placement;
        float x;
        float y;
        switch (use) {
            case LEFT:
                x = box.left - gap - width;
                y = (box.top + box.bottom) / 2f - height / 2f;
                break;
            case ABOVE:
                x = (box.left + box.right) / 2f - width / 2f;
                y = box.top + gap;
                break;
            case BELOW:
                x = (box.left + box.right) / 2f - width / 2f;
                y = box.bottom - gap - height;
                break;
            case COVER:
                x = box.left + (box.right - box.left - width) / 2f;
                y = (box.top + box.bottom) / 2f - height / 2f;
                break;
            case RIGHT:
            default:
                x = box.right + gap;
                y = (box.top + box.bottom) / 2f - height / 2f;
                break;
        }
        return new float[]{
                Math.max(0f, Math.min(x, Math.max(0f, pageWidth - width))),
                Math.max(0f, Math.min(y, Math.max(0f, pageHeight - height)))};
    }

        /** 列出 PDF 里所有签名域及其矩形，便于核对"章会盖在哪"。 */
    public static List<FieldInfo> list(Path pdf) throws IOException {
        if (pdf == null || !Files.isRegularFile(pdf)) {
            throw new IOException("PDF 不存在: " + pdf);
        }
        List<FieldInfo> result = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
            PDAcroForm form = doc.getDocumentCatalog().getAcroForm();
            if (form == null) {
                return result;
            }
            for (PDField field : form.getFields()) {
                if (!(field instanceof PDSignatureField)) {
                    continue;
                }
                for (PDAnnotationWidget widget : ((PDSignatureField) field).getWidgets()) {
                    PDRectangle r = widget.getRectangle();
                    int page = -1;
                    for (int i = 0; i < doc.getNumberOfPages(); i++) {
                        if (doc.getPage(i).getAnnotations().contains(widget)) {
                            page = i;
                            break;
                        }
                    }
                    boolean signed = ((PDSignatureField) field).getSignature() != null;
                    result.add(new FieldInfo(field.getFullyQualifiedName(), page,
                            r == null ? 0 : r.getLowerLeftX(), r == null ? 0 : r.getLowerLeftY(),
                            r == null ? 0 : r.getWidth(), r == null ? 0 : r.getHeight(), signed));
                }
            }
        }
        return result;
    }

        /** 签名域信息。 */
    public static final class FieldInfo {
        private final String name;
        private final int pageIndex;
        private final float x;
        private final float y;
        private final float width;
        private final float height;
        private final boolean signed;

        FieldInfo(String name, int pageIndex, float x, float y, float width, float height, boolean signed) {
            this.name = name;
            this.pageIndex = pageIndex;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.signed = signed;
        }

        public String getName() {
            return name;
        }

                /** 所在页（0 基），-1 表示没关联到页面。 */
        public int getPageIndex() {
            return pageIndex;
        }

        public float getX() {
            return x;
        }

        public float getY() {
            return y;
        }

        public float getWidth() {
            return width;
        }

        public float getHeight() {
            return height;
        }

        public boolean isSigned() {
            return signed;
        }

        @Override
        public String toString() {
            return "签名域「" + name + "」第 " + (pageIndex + 1) + " 页 "
                    + "rect=[" + x + ", " + y + ", " + width + ", " + height + "] "
                    + (signed ? "已签署" : "待签署");
        }
    }

    private static String uniqueFieldName(PDAcroForm form, String prefix) {
        int i = 1;
        while (form.getField(prefix + i) != null) {
            i++;
        }
        return prefix + i;
    }
}
