/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.stamp;

import org.astec.wordpdf.pdf.PdfTextLocator;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.util.Matrix;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * PDF 电子印章（图片印章），可直接盖在已生成的 PDF 上。
 */
public class PdfSeal {

        /** 相对锚定文字的位置 */
    public enum Placement {
                /** 压在文字上（盖章常见做法），章中心与锚点中心重合 */
        COVER,
                /** 章左边缘贴锚点左边缘，纵向仍以锚点中心对齐 */
        LEFT_EDGE,
                /** 文字右侧 */
        RIGHT,
                /** 文字左侧 */
        LEFT,
                /** 文字上方 */
        ABOVE,
                /** 文字下方 */
        BELOW
    }

    private final Path imageFile;
        /** 印章宽度（pt）。默认 110pt ≈ 3.9cm，接近标准公章直径 */
    private float width = 110f;
    private float alpha = 0.92f;
    private float rotation = 0f;
    private String keyword;
    private String placeholderKey;
    private int occurrence = 1;
    private Placement placement = Placement.COVER;
    private float offsetX = 0f;
    private float offsetY = 0f;
    private float percentX = Float.NaN;
    private float percentY = Float.NaN;
    private int[] pages;
    private boolean perforation = false;
        /** 骑缝章每页切片的可见比例（1.0 = 完整一片） */
    private float perforationVisible = 1.0f;

        /** 图片实际不透明区域（忽略透明留白），定位以可见章为准。 */
    private float visibleLeft = 0f, visibleRight = 1f, visibleTop = 0f, visibleBottom = 1f;

    private PdfSeal(Path imageFile) {
        this.imageFile = imageFile.toAbsolutePath();
    }

        /** 创建一个印章。图片建议用透明底 PNG。 */
    public static PdfSeal of(Path imageFile) {
        if (imageFile == null) {
            throw new IllegalArgumentException("印章图片不能为 null");
        }
        return new PdfSeal(imageFile);
    }

    /**
     * 按<b>模板占位符</b>锚定：盖到 Word 模板里 {@code ${key}} 所在的位置。
     */
    public PdfSeal anchorByPlaceholder(String key) {
        String clean = cleanPlaceholder(key);
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("占位符名不能为空，例如 anchorByPlaceholder(\"seal\")");
        }
        this.placeholderKey = clean;
        this.keyword = sentinelOf(clean);


        this.placement = Placement.LEFT_EDGE;
        return this;
    }

        /** 占位符锚定用的 key（没设置返回 null）。 */
    public String getPlaceholderKey() {
        return placeholderKey;
    }

        /** 去掉 ${} 包裹与空白，得到纯 key。 */
    static String cleanPlaceholder(String key) {
        if (key == null) {
            return "";
        }
        String k = key.trim();
        if (k.startsWith("${") && k.endsWith("}")) {
            k = k.substring(2, k.length() - 1);
        } else if (k.startsWith("$") && k.length() > 1) {
            k = k.substring(1);
        }
        return k.trim();
    }

    /**
     * 占位符对应的隐形标记文本（白色印刷）。
     */
    public static String sentinelOf(String key) {
        String clean = cleanPlaceholder(key);
        return "S##SEAL" + Integer.toHexString(clean.hashCode()) + "##";
    }

        /** 占位符填充值右侧的隐形边界标记。 */
    public static String endSentinelOf(String key) {
        String clean = cleanPlaceholder(key);
        return "E##SEAL" + Integer.toHexString(clean.hashCode()) + "##";
    }

        /** 按文字锚定：在出现该文字的页面上盖，位置见 {@link #setPlacement}。 */
    public PdfSeal anchorByText(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) {
            throw new IllegalArgumentException("锚定关键词不能为空");
        }
        this.keyword = keyword;
        return this;
    }

        /** 按百分比坐标定位（0~1，原点左下角），所有页都盖。 */
    public PdfSeal anchorAt(float percentX, float percentY) {
        if (percentX < 0 || percentX > 1 || percentY < 0 || percentY > 1) {
            throw new IllegalArgumentException("坐标百分比必须在 0~1 之间");
        }
        this.percentX = percentX;
        this.percentY = percentY;
        return this;
    }

    /**
     * 同一关键词在一页里出现多次时，指定用第几次出现（1 开始，默认 1）。
     */
    public PdfSeal setOccurrence(int occurrence) {
        if (occurrence == 0) {
            throw new IllegalArgumentException("occurrence 不能为 0：从 1 开始数，负数表示倒数");
        }
        this.occurrence = occurrence;
        return this;
    }

        /** 相对锚定文字的位置，默认 {@link Placement#COVER}（压在文字上）。 */
    public PdfSeal setPlacement(Placement placement) {
        this.placement = placement == null ? Placement.COVER : placement;
        return this;
    }

        /** 微调偏移（pt，向右 / 向上为正）。 */
    public PdfSeal setOffset(float dx, float dy) {
        this.offsetX = dx;
        this.offsetY = dy;
        return this;
    }

        /** 印章宽度（pt），高度按图片比例自动算。 */
    public PdfSeal setWidth(float widthPt) {
        if (widthPt <= 0) {
            throw new IllegalArgumentException("印章宽度必须大于 0");
        }
        this.width = widthPt;
        return this;
    }

        /** 透明度 0~1，默认 0.92。 */
    public PdfSeal setAlpha(float alpha) {
        if (alpha < 0 || alpha > 1) {
            throw new IllegalArgumentException("透明度必须在 0~1 之间");
        }
        this.alpha = alpha;
        return this;
    }

        /** 旋转角度（度，逆时针），默认 0。 */
    public PdfSeal setRotation(float degrees) {
        this.rotation = degrees;
        return this;
    }

        /** 只在这些页（1 开始）盖章；不调用则按关键词所在页或全部页。 */
    public PdfSeal setPages(int... pages) {
        this.pages = pages;
        return this;
    }

        /** 切换成骑缝章模式：按页数切片，每页显示一片。 */
    public PdfSeal perforation() {
        this.perforation = true;
        return this;
    }

        /** 骑缝章每页切片的可见比例，默认 1.0；调小一点会让露出部分更少更自然。 */
    public PdfSeal setPerforationVisibleRatio(float ratio) {
        if (ratio <= 0 || ratio > 1) {
            throw new IllegalArgumentException("可见比例必须在 0~1 之间");
        }
        this.perforationVisible = ratio;
        return this;
    }

        /** 是否骑缝章模式。 */
    public boolean isPerforation() {
        return perforation;
    }

        /** 把印章画到文档上（供 {@code PdfStamper} 调用）。 */
    void apply(PDDocument doc) throws IOException {
        if (!Files.isRegularFile(imageFile)) {
            throw new IOException("印章图片不存在: " + imageFile);
        }
        PDImageXObject img = PDImageXObject.createFromFile(imageFile.toString(), doc);
        readVisibleBounds(img);
        float height = width * img.getHeight() / (float) img.getWidth();
        if (!perforation) {
            float[] vs = visibleSize(height);
            if (vs[0] <= 0 || vs[1] <= 0) {
                throw new IOException("印章图片没有可见内容: " + imageFile);
            }
        }
        if (perforation) {
            applyPerforation(doc, img, height);
        } else {
            applyEachPage(doc, img, height);
        }
    }

    /**
     * 读取 PNG 中实际有内容的区域。
     */
    private void readVisibleBounds(PDImageXObject img) throws IOException {
        visibleLeft = 0f;
        visibleRight = 1f;
        visibleTop = 0f;
        visibleBottom = 1f;
        BufferedImage bi = ImageIO.read(imageFile.toFile());
        if (bi == null) {
            return;
        }
        int minX = bi.getWidth(), maxX = -1, minY = bi.getHeight(), maxY = -1;
        for (int y = 0; y < bi.getHeight(); y++) {
            for (int x = 0; x < bi.getWidth(); x++) {
                int a = (bi.getRGB(x, y) >>> 24) & 0xFF;
                if (a > 8) {
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                    minY = Math.min(minY, y);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (maxX < 0) {
            return;
        }
        visibleLeft = minX / (float) bi.getWidth();
        visibleRight = (maxX + 1) / (float) bi.getWidth();
        visibleTop = minY / (float) bi.getHeight();
        visibleBottom = (maxY + 1) / (float) bi.getHeight();
    }

        /** 可见章宽高（pt）。 */
    private float[] visibleSize(float height) {
        return new float[]{width * (visibleRight - visibleLeft), height * (visibleBottom - visibleTop)};
    }


    private void applyEachPage(PDDocument doc, PDImageXObject img, float height) throws IOException {
        List<Integer> targets = resolveTargets(doc);
        int drawn = 0;
        float[] vs = visibleSize(height);
        for (int index : targets) {
            PDPage page = doc.getPage(index);

            float[] center = locate(doc, index, page, vs[0], vs[1]);
            if (center == null) {
                continue;
            }

            float visibleMidX = (visibleLeft + visibleRight) / 2f;
            float visibleMidY = 1f - (visibleTop + visibleBottom) / 2f;
            float imageX = center[0] - visibleMidX * width;
            float imageY = center[1] - visibleMidY * height;
            try (PDPageContentStream cs = new PDPageContentStream(
                    doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                cs.saveGraphicsState();
                cs.setGraphicsStateParameters(PdfWatermark.alphaState(alpha));
                if (rotation != 0f) {
                    cs.transform(Matrix.getRotateInstance(Math.toRadians(rotation), center[0], center[1]));
                }
                cs.drawImage(img, imageX, imageY, width, height);
                cs.restoreGraphicsState();
            }
            drawn++;
        }
        if (drawn == 0) {
            throw new IllegalStateException("没有可盖章的页面：关键词「" + keyword + "」" + occurrenceHint()
                    + "在指定页里都没找到。请检查文字是否被转成了图片，或用 setPages(int...) 指定页码。");
        }
    }

    /**
     * 算出「可见章」中心点（PDF 坐标）；返回 null 表示该页不盖。
     */
    private float[] locate(PDDocument doc, int pageIndex, PDPage page,
                           float visibleWidth, float visibleHeight) throws IOException {
        float pageWidth = page.getMediaBox().getWidth();
        float pageHeight = page.getMediaBox().getHeight();

        if (keyword != null) {
            PdfTextLocator.Box box = PdfTextLocator.find(doc, pageIndex, keyword, occurrence);
            if (box == null) {
                return null;
            }
            float cx = box.centerX();
            float cy = box.centerY();
            float gap = 4f;
            switch (placement) {
                case LEFT_EDGE:
                    cx = box.left + visibleWidth / 2f;
                    break;
                case RIGHT:
                    cx = box.right + gap + visibleWidth / 2f;
                    break;
                case LEFT:
                    cx = box.left - gap - visibleWidth / 2f;
                    break;
                case ABOVE:
                    cy = box.top + gap + visibleHeight / 2f;
                    break;
                case BELOW:
                    cy = box.bottom - gap - visibleHeight / 2f;
                    break;
                default:
                    break;
            }
            return new float[]{cx + offsetX, cy + offsetY};
        }
        if (!Float.isNaN(percentX)) {
            return new float[]{pageWidth * percentX + offsetX, pageHeight * percentY + offsetY};
        }
        throw new IllegalStateException("印章位置未指定：请先调用 anchorByText(关键词) 或 anchorAt(x, y)");
    }


    private void applyPerforation(PDDocument doc, PDImageXObject img, float sealHeight)
            throws IOException {
        List<Integer> targets = pages == null ? allPages(doc) : selectPages(doc, pages);
        int count = targets.size();
        if (count == 0) {
            return;
        }
        float sliceWidth = width / count;
        for (int k = 0; k < count; k++) {
            PDPage page = doc.getPage(targets.get(k));
            float pageWidth = page.getMediaBox().getWidth();
            float pageHeight = page.getMediaBox().getHeight();
            float band = Math.min(sliceWidth * perforationVisible, pageWidth);
            float bandX = pageWidth - band;
            float centerY = pageHeight / 2f;

            try (PDPageContentStream cs = new PDPageContentStream(
                    doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                cs.saveGraphicsState();
                cs.setGraphicsStateParameters(PdfWatermark.alphaState(alpha));

                cs.addRect(bandX, 0, band, pageHeight);
                cs.clip();
                if (rotation != 0f) {
                    cs.transform(Matrix.getRotateInstance(
                            Math.toRadians(rotation), bandX + band / 2f, centerY));
                }
                float imageLeft = bandX - k * sliceWidth;
                cs.drawImage(img, imageLeft, centerY - sealHeight / 2f, width, sealHeight);
                cs.restoreGraphicsState();
            }
        }
    }


    private List<Integer> resolveTargets(PDDocument doc) {
        if (pages != null) {
            return selectPages(doc, pages);
        }
        if (keyword != null) {
            List<Integer> hits = new ArrayList<>();
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                try {
                    if (PdfTextLocator.find(doc, i, keyword, occurrence) != null) {
                        hits.add(i);
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("定位关键词「" + keyword + "」失败: " + e.getMessage(), e);
                }
            }
            if (hits.isEmpty()) {
                throw new IllegalStateException("PDF 里找不到锚定关键词「" + keyword
                        + "」" + occurrenceHint() + "。可检查文字是否被转成了图片，"
                        + "或换用更长的关键词片段（如带上后面的冒号/编号）、"
                        + "用 setPages(int...) 指定页码、anchorAt() 改用坐标。");
            }
            return hits;
        }
        return allPages(doc);
    }

    private String occurrenceHint() {
        if (occurrence == 1) {
            return "";
        }
        return occurrence > 0
                ? "（第 " + occurrence + " 次出现，这页可能没有这么多处）"
                : "（倒数第 " + (-occurrence) + " 次出现，这页可能没有这么多处）";
    }

    private static List<Integer> allPages(PDDocument doc) {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < doc.getNumberOfPages(); i++) {
            list.add(i);
        }
        return list;
    }

    private static List<Integer> selectPages(PDDocument doc, int[] pages) {
        List<Integer> list = new ArrayList<>();
        for (int p : pages) {
            if (p >= 1 && p <= doc.getNumberOfPages()) {
                list.add(p - 1);
            }
        }
        return list;
    }
}
