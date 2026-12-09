/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.stamp;

import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.util.Matrix;

import java.awt.Color;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * PDF 水印：文字水印 / 图片水印，直接叠加在已生成的 PDF 上，不改 Word 模板。
 */
public class PdfWatermark {

        /** 水印类型 */
    public enum Kind { TEXT, IMAGE }


    public static final float HORIZONTAL = 0f;
    public static final float VERTICAL = 90f;
    public static final float DIAGONAL_UP = 45f;
    public static final float DIAGONAL_DOWN = -45f;

        /** 系统里可用于中文水印的字体，按优先级排列（找到第一个就用）。 */
    private static final String[] DEFAULT_CJK_FONTS = {
            "C:/Windows/Fonts/msyh.ttc",
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/Deng.ttf",
            "C:/Windows/Fonts/simsun.ttc",
            "/System/Library/Fonts/PingFang.ttc",
            "/System/Library/Fonts/STHeiti Light.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc"
    };

        /**
     * .ttc 字体集合要在文档保存（子集化）时仍然可读，这里持有引用避免被回收/关闭。
     * 数量极少（每种字体集合一个），可忽略内存占用。
     */
    private static final List<TrueTypeCollection> FONT_COLLECTIONS = new ArrayList<>();

    private final Kind kind;
    private String text;
    private Path imageFile;
    private Path fontFile;
    private float fontSize = 48f;
    private int rgb = 0x808080;
    private float alpha = 0.12f;
    private float rotation = 45f;
    private boolean tiled = true;
    private float imageScale = 0.45f;
    private int[] pages;

        /** 定点模式：每个坐标放一个水印（百分比 0~1，原点左下角）。非空时优先于 tiled。 */
    private final List<float[]> points = new ArrayList<>();
        /** 平铺间隔：倍数（相对字号/图片尺寸）与 pt 绝对值，pt 优先。null 倍数表示用各类型默认值。 */
    private Float gapRatioX;
    private Float gapRatioY;
    private Float gapPtX;
    private Float gapPtY;

    private PdfWatermark(Kind kind) {
        this.kind = kind;
    }

        /** 文字水印。 */
    public static PdfWatermark text(String text) {
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("水印文字不能为空");
        }
        PdfWatermark wm = new PdfWatermark(Kind.TEXT);
        wm.text = text;
        return wm;
    }

        /** 图片水印（PNG 透明底、JPG 都支持）。 */
    public static PdfWatermark image(Path imageFile) {
        if (imageFile == null) {
            throw new IllegalArgumentException("水印图片不能为 null");
        }
        PdfWatermark wm = new PdfWatermark(Kind.IMAGE);
        wm.imageFile = imageFile.toAbsolutePath();
        wm.rotation = 0f;
        wm.alpha = 0.08f;
        return wm;
    }

        /** 指定水印字体文件（.ttf / .otf / .ttc），中文水印需要。 */
    public PdfWatermark setFont(Path fontFile) {
        this.fontFile = fontFile == null ? null : fontFile.toAbsolutePath();
        return this;
    }

        /** 字号（pt），默认 48。 */
    public PdfWatermark setFontSize(float fontSize) {
        if (fontSize <= 0) {
            throw new IllegalArgumentException("字号必须大于 0");
        }
        this.fontSize = fontSize;
        return this;
    }

        /** 颜色，默认 0x808080 中灰。 */
    public PdfWatermark setColor(int rgb) {
        this.rgb = rgb;
        return this;
    }

        /** 透明度 0~1，默认 0.12（文字） / 0.08（图片）。 */
    public PdfWatermark setAlpha(float alpha) {
        if (alpha < 0 || alpha > 1) {
            throw new IllegalArgumentException("透明度必须在 0~1 之间");
        }
        this.alpha = alpha;
        return this;
    }

        /** 旋转角度（度，逆时针），文字默认 45，图片默认 0。 */
    public PdfWatermark setRotation(float degrees) {
        this.rotation = degrees;
        return this;
    }

        /** 是否平铺整个页面，默认 true；false 表示只在页面正中放一个。 */
    public PdfWatermark setTiled(boolean tiled) {
        this.tiled = tiled;
        return this;
    }

        /** 图片水印宽度占页面宽度的比例，默认 0.45。 */
    public PdfWatermark setImageScale(float imageScale) {
        if (imageScale <= 0) {
            throw new IllegalArgumentException("图片缩放比例必须大于 0");
        }
        this.imageScale = imageScale;
        return this;
    }

        /** 只在这些页（1 开始）加水印；不调用表示所有页。 */
    public PdfWatermark setPages(int... pages) {
        this.pages = pages;
        return this;
    }

    /**
     * 添加一个"定点水印"：在该百分比坐标放<b>一个</b>水印。
     */
    public PdfWatermark at(float xPercent, float yPercent) {
        if (xPercent < 0 || xPercent > 1 || yPercent < 0 || yPercent > 1) {
            throw new IllegalArgumentException("定点坐标必须在 0~1 之间: x=" + xPercent + ", y=" + yPercent);
        }
        points.add(new float[]{xPercent, yPercent});
        return this;
    }

        /** 是否已经设置了定点坐标。 */
    public boolean hasPositions() {
        return !points.isEmpty();
    }

    /**
     * 设置平铺间隔（<b>倍数</b>）：相对水印尺寸的横向/纵向间距倍数。
     */
    public PdfWatermark setGapRatio(float ratioX, float ratioY) {
        if (ratioX <= 0 || ratioY <= 0) {
            throw new IllegalArgumentException("间隔倍数必须大于 0");
        }
        this.gapRatioX = ratioX;
        this.gapRatioY = ratioY;
        return this;
    }

    /**
     * 设置平铺间隔（<b>pt 绝对值</b>），覆盖倍数设置。
     */
    public PdfWatermark setGapPt(float xPt, float yPt) {
        if (xPt <= 0 || yPt <= 0) {
            throw new IllegalArgumentException("间隔 pt 必须大于 0");
        }
        this.gapPtX = xPt;
        this.gapPtY = yPt;
        return this;
    }

        /** 水印文字（图片水印返回 null）。 */
    public String getText() {
        return text;
    }

        /** 把水印画到文档的每一张目标页上（包级可见，供 {@link PdfStamper} 调用）。 */
    void apply(PDDocument doc) throws IOException {
        if (kind == Kind.TEXT) {
            PDFont font = resolveFont(doc, text);
            for (PDPage page : targetPages(doc)) {
                drawText(doc, page, font);
            }
        } else {
            if (!Files.isRegularFile(imageFile)) {
                throw new IOException("水印图片不存在: " + imageFile);
            }
            PDImageXObject img = PDImageXObject.createFromFile(imageFile.toString(), doc);
            for (PDPage page : targetPages(doc)) {
                drawImage(doc, page, img);
            }
        }
    }

    private List<PDPage> targetPages(PDDocument doc) {
        List<PDPage> list = new ArrayList<>();
        for (int i = 0; i < doc.getNumberOfPages(); i++) {
            if (pages == null || contains(pages, i + 1)) {
                list.add(doc.getPage(i));
            }
        }
        return list;
    }

    private static boolean contains(int[] arr, int value) {
        for (int v : arr) {
            if (v == value) {
                return true;
            }
        }
        return false;
    }


    private void drawText(PDDocument doc, PDPage page, PDFont font) throws IOException {
        float w = page.getMediaBox().getWidth();
        float h = page.getMediaBox().getHeight();
        float cx = w / 2f;
        float cy = h / 2f;
        float textWidth = font.getStringWidth(text) / 1000f * fontSize;

        try (PDPageContentStream cs = new PDPageContentStream(
                doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
            cs.saveGraphicsState();
            cs.setGraphicsStateParameters(alphaState(alpha));
            cs.setNonStrokingColor(new Color(rgb));
            cs.setFont(font, fontSize);

            if (hasPositions()) {

                for (float[] p : points) {
                    float px = w * p[0];
                    float py = h * p[1];
                    cs.saveGraphicsState();
                    cs.transform(Matrix.getRotateInstance(Math.toRadians(rotation), px, py));
                    writeText(cs, px - textWidth / 2f, py - fontSize * 0.35f);
                    cs.restoreGraphicsState();
                }
            } else if (tiled) {

                cs.transform(Matrix.getRotateInstance(Math.toRadians(rotation), cx, cy));
                float stepX = gapPtX != null ? gapPtX
                        : textWidth + fontSize * (gapRatioX != null ? gapRatioX : 2.5f);
                float stepY = gapPtY != null ? gapPtY
                        : fontSize * (gapRatioY != null ? gapRatioY : 3.5f);
                float diag = (float) Math.sqrt(w * w + h * h) / 2f;
                for (float y = -diag; y <= diag; y += stepY) {
                    for (float x = -diag; x <= diag; x += stepX) {
                        writeText(cs, x, y);
                    }
                }
            } else {

                cs.transform(Matrix.getRotateInstance(Math.toRadians(rotation), cx, cy));
                writeText(cs, -textWidth / 2f, -fontSize * 0.35f);
            }
            cs.restoreGraphicsState();
        }
    }

    private void writeText(PDPageContentStream cs, float x, float y) throws IOException {
        cs.beginText();
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }


    private void drawImage(PDDocument doc, PDPage page, PDImageXObject img) throws IOException {
        float w = page.getMediaBox().getWidth();
        float h = page.getMediaBox().getHeight();
        float iw = w * imageScale;
        float ih = iw * img.getHeight() / (float) img.getWidth();

        try (PDPageContentStream cs = new PDPageContentStream(
                doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
            cs.saveGraphicsState();
            cs.setGraphicsStateParameters(alphaState(alpha));

            if (hasPositions()) {

                for (float[] p : points) {
                    float px = w * p[0];
                    float py = h * p[1];
                    cs.saveGraphicsState();
                    cs.transform(Matrix.getRotateInstance(Math.toRadians(rotation), px, py));
                    cs.drawImage(img, px - iw / 2f, py - ih / 2f, iw, ih);
                    cs.restoreGraphicsState();
                }
            } else {

                cs.transform(Matrix.getRotateInstance(Math.toRadians(rotation), w / 2f, h / 2f));
                if (tiled) {
                    float stepX = gapPtX != null ? gapPtX : iw * (gapRatioX != null ? gapRatioX : 1.8f);
                    float stepY = gapPtY != null ? gapPtY : ih * (gapRatioY != null ? gapRatioY : 1.8f);
                    float diag = (float) Math.sqrt(w * w + h * h) / 2f;
                    for (float y = -diag; y <= diag; y += stepY) {
                        for (float x = -diag; x <= diag; x += stepX) {
                            cs.drawImage(img, x, y, iw, ih);
                        }
                    }
                } else {
                    cs.drawImage(img, -iw / 2f, -ih / 2f, iw, ih);
                }
            }
            cs.restoreGraphicsState();
        }
    }

        /** 透明度图形状态（水印和印章共用）。 */
    static PDExtendedGraphicsState alphaState(float alpha) {
        PDExtendedGraphicsState gs = new PDExtendedGraphicsState();
        gs.setNonStrokingAlphaConstant(alpha);
        gs.setStrokingAlphaConstant(alpha);
        gs.setAlphaSourceFlag(true);
        return gs;
    }


    /**
     * 解析水印用字体：
     */
    private PDFont resolveFont(PDDocument doc, String content) throws IOException {
        if (fontFile != null) {
            if (!Files.isRegularFile(fontFile)) {
                throw new IOException("水印字体文件不存在: " + fontFile);
            }
            return loadFont(doc, fontFile);
        }
        if (isAscii(content)) {
            return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        }
        for (String candidate : DEFAULT_CJK_FONTS) {
            Path p = Paths.get(candidate);
            if (Files.isRegularFile(p)) {
                return loadFont(doc, p);
            }
        }
        throw new IOException("水印文字含中文，但系统里没找到可用的中文字体。"
                + "请用 PdfWatermark.setFont(Path) 指定一个 .ttf/.otf/.ttc 字体文件。");
    }

        /** 加载字体文件，.ttc 取第一个字体；子集嵌入，避免 PDF 体积暴涨。 */
    static PDFont loadFont(PDDocument doc, Path fontFile) throws IOException {
        String name = fontFile.getFileName().toString().toLowerCase();
        if (name.endsWith(".ttc")) {
            TrueTypeCollection ttc = new TrueTypeCollection(fontFile.toFile());
            FONT_COLLECTIONS.add(ttc);
            List<TrueTypeFont> fonts = new ArrayList<>();
            ttc.processAllFonts(fonts::add);
            if (fonts.isEmpty()) {
                throw new IOException("字体集合里没有可用字体: " + fontFile);
            }
            return PDType0Font.load(doc, fonts.get(0), true);
        }
        try (java.io.InputStream in = Files.newInputStream(fontFile)) {
            return PDType0Font.load(doc, in, true);
        }
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 126) {
                return false;
            }
        }
        return true;
    }
}
