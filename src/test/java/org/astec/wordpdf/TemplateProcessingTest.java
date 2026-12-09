/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDFontDescriptor;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.poi.xwpf.usermodel.BreakType;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import org.astec.wordpdf.converter.Docx4jPdfConverter;
import org.astec.wordpdf.data.JsonData;
import org.astec.wordpdf.pdf.PdfTextLocator;
import org.astec.wordpdf.sign.PdfDigitalSignature;
import org.astec.wordpdf.sign.PdfRemoteSigner;
import org.astec.wordpdf.sign.PdfSignatureField;
import org.astec.wordpdf.sign.PdfSignatureVerifier;
import org.astec.wordpdf.stamp.PdfSeal;
import org.astec.wordpdf.stamp.PdfStamper;
import org.astec.wordpdf.stamp.PdfWatermark;
import org.astec.wordpdf.template.PlaceholderReplacer;
import org.astec.wordpdf.template.TableRowExpander;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 组件功能测试（JUnit 5，同时可用 main 方法直接运行）。
 */
public class TemplateProcessingTest {

        /** 测试产物统一输出目录 */
    private static final Path OUT = Paths.get("target", "test-output");


    @Test
    public void testPlaceholderReplacement() throws Exception {
        XWPFDocument doc = new XWPFDocument();


        XWPFParagraph p = doc.createParagraph();
        p.createRun().setText("提单号: ${blN");
        p.createRun().setText("o}, 日期: ${date}");

        Map<String, Object> data = new HashMap<>();
        data.put("blNo", "BL-2026-001234");
        data.put("date", "2026-12-08");

        PlaceholderReplacer.replace(doc, data);

        assertEquals("提单号: BL-2026-001234, 日期: 2026-12-08",
                p.getText(), "正文占位符（跨 Run）");
        doc.close();
    }


    @Test
    public void testCaseInsensitiveKeyFallback() throws Exception {
        XWPFDocument doc = new XWPFDocument();
        XWPFParagraph p = doc.createParagraph();
        p.createRun().setText("S=${shipper};C=${consignee};N=${notify}");

        Map<String, Object> data = new HashMap<>();
        data.put("Shipper", "AAA");
        data.put("Consignee", "BBB");
        data.put("Notify", "CCC");

        assertTrue(PlaceholderReplacer.findUnresolved(doc, data).isEmpty(),
                "忽略大小写后不应有缺失占位符");
        PlaceholderReplacer.replace(doc, data);

        assertEquals("S=AAA;C=BBB;N=CCC", p.getText(), "大小写不一致的 key 也应填上");
        doc.close();


        XWPFDocument doc2 = new XWPFDocument();
        XWPFParagraph p2 = doc2.createParagraph();
        p2.createRun().setText("${shipper}");
        Map<String, Object> d2 = new HashMap<>();
        d2.put("shipper", "EXACT");
        d2.put("Shipper", "FALLBACK");
        PlaceholderReplacer.replace(doc2, d2);
        assertEquals("EXACT", p2.getText(), "精确匹配应优先于大小写回退");
        doc2.close();


        XWPFDocument doc3 = new XWPFDocument();
        XWPFParagraph p3 = doc3.createParagraph();
        p3.createRun().setText("V=${shipper}");
        Map<String, Object> d3 = new HashMap<>();
        d3.put("Shipper", "A");
        d3.put("SHIPPER", "B");
        PlaceholderReplacer.replace(doc3, d3);
        assertEquals("V=", p3.getText(), "歧义 key 不应随意挑一个值");
        doc3.close();
    }


    @Test
    public void testJsonDataInput() throws Exception {
        String json = "{"
                + "\"blNo\":\"BL-2026-001234\","
                + "\"shipper\":{\"name\":\"深圳某某有限公司\",\"tel\":\"+86-755-12345678\"},"
                + "\"grossWeight\":92378.000,"
                + "\"packages\":342,"
                + "\"hazardous\":false,"
                + "\"remark\":\"第一行\\n第二行\","
                + "\"goods\":["
                + "{\"no\":1,\"desc\":\"WIDGET A\",\"qty\":120},"
                + "{\"no\":2,\"desc\":\"WIDGET B\",\"qty\":80}"
                + "]}";

        Map<String, Object> data = JsonData.parse(json);


        assertEquals("BL-2026-001234", data.get("blNo"));
        assertEquals(Integer.valueOf(342), data.get("packages"), "整数应解析成 Integer");
        assertEquals(Boolean.FALSE, data.get("hazardous"), "false 应解析成 Boolean");
        assertTrue(data.get("grossWeight") instanceof BigDecimal, "小数应解析成 BigDecimal");
        assertEquals("92378.000", String.valueOf(data.get("grossWeight")), "小数应保留原始小数位");
        assertEquals("第一行\n第二行", data.get("remark"), "\\n 应解析成真换行");
        assertEquals("深圳某某有限公司", ((Map<?, ?>) data.get("shipper")).get("name"), "嵌套对象");
        assertTrue(data.get("goods") instanceof List, "数组应解析成 List");
        assertEquals(2, ((List<?>) data.get("goods")).size());


        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText(
                "B/L: ${blNo} | SHIPPER: ${shipper.name} | TEL: ${shipper.tel}"
                        + " | GW: ${grossWeight} | PKG: ${packages}");
        doc.createParagraph().createRun().setText("REMARK: ${remark}");
        XWPFTable table = doc.createTable(2, 3);
        table.getRow(0).getCell(0).setText("No.");
        table.getRow(0).getCell(1).setText("Description");
        table.getRow(0).getCell(2).setText("Qty");
        table.getRow(1).getCell(0).setText("${goods.no}");
        table.getRow(1).getCell(1).setText("${goods.desc}");
        table.getRow(1).getCell(2).setText("${goods.qty}");

        TableRowExpander.expand(doc, data);
        PlaceholderReplacer.replace(doc, data);

        assertEquals("B/L: BL-2026-001234 | SHIPPER: 深圳某某有限公司 | TEL: +86-755-12345678"
                        + " | GW: 92378.000 | PKG: 342",
                doc.getParagraphs().get(0).getText(), "JSON 的嵌套字段与数字应正确填充");

        String remark = doc.getParagraphs().get(1).getText();
        assertTrue(remark.contains("第一行") && remark.contains("第二行"), "换行内容都应写入");

        XWPFTable result = doc.getTables().get(0);
        assertEquals(3, result.getRows().size(), "表头 1 + 货物 2");
        assertEquals("WIDGET A", result.getRow(1).getCell(1).getText(), "JSON 数组第 1 条");
        assertEquals("WIDGET B", result.getRow(2).getCell(1).getText(), "JSON 数组第 2 条");


        Path tpl = OUT.resolve("json-template.docx");
        Path pdf = OUT.resolve("json-test.pdf");
        writeDocx(doc, tpl);
        new WordToPdfGenerator().generate(tpl, pdf, json);

        String text;
        try (PDDocument pd = Loader.loadPDF(pdf.toFile())) {
            text = new PDFTextStripper().getText(pd);
        }
        String flat = text.replaceAll("\\s+", "");
        assertTrue(flat.contains("BL-2026-001234"));
        assertTrue(flat.contains("WIDGETA") && flat.contains("WIDGETB"), "表格 2 行都应渲染");
        assertTrue(flat.contains("92378.000"), "小数原样进入 PDF，实际=" + text);
        assertTrue(flat.contains("第一行") && flat.contains("第二行"), "换行应生效");


        Object jsonObject = new Object() {
            @Override
            public String toString() {
                return "{\"blNo\":\"FROM-OBJECT\"}";
            }
        };
        assertEquals("FROM-OBJECT", JsonData.of(jsonObject).get("blNo"));

        assertEquals(data, JsonData.of(new LinkedHashMap<>(data)));


        IllegalArgumentException bad = assertThrows(IllegalArgumentException.class,
                () -> JsonData.parse("{\"a\": 1,}"), "尾逗号应报错");
        assertTrue(bad.getMessage().contains("第 1 行"), "错误信息应带行列号，实际=" + bad.getMessage());

        IllegalArgumentException topLevel = assertThrows(IllegalArgumentException.class,
                () -> JsonData.parse("[{\"a\":1}]"), "顶层数组应给出明确提示");
        assertTrue(topLevel.getMessage().contains("顶层必须是 JSON 对象"),
                "顶层数组应提示包一层，实际=" + topLevel.getMessage());


        String roundTrip = JsonData.toJson(data);
        assertEquals(data.keySet(), JsonData.parse(roundTrip).keySet(), "toJson 应可被再次解析");
    }


    @Test
    public void testTrimTrailingEmptyParagraphs() throws Exception {

        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("正文最后一行");
        doc.createParagraph();
        doc.createParagraph();
        assertEquals(2, WordToPdfGenerator.trimTrailingEmptyParagraphs(doc), "应清除 2 个末尾空段落");
        assertEquals(1, doc.getBodyElements().size(), "只剩正文段落");
        doc.close();


        XWPFDocument doc2 = new XWPFDocument();
        doc2.createParagraph().createRun().setText("只有正文");
        assertEquals(0, WordToPdfGenerator.trimTrailingEmptyParagraphs(doc2));
        assertEquals(1, doc2.getBodyElements().size());
        doc2.close();


        XWPFDocument doc3 = new XWPFDocument();
        doc3.createParagraph().createRun().setText("标题");
        doc3.createTable(1, 2);
        doc3.createParagraph();
        assertTrue(WordToPdfGenerator.trimTrailingEmptyParagraphs(doc3) >= 1);
        List<IBodyElement> body3 = doc3.getBodyElements();
        assertTrue(body3.get(body3.size() - 1) instanceof XWPFParagraph, "表格后必须保留一个段落");
        doc3.close();
    }


    @Test
    public void testTableRowExpansion() throws Exception {
        XWPFDocument doc = new XWPFDocument();
        XWPFTable table = doc.createTable(2, 3);
        table.getRow(0).getCell(0).setText("Description");
        table.getRow(0).getCell(1).setText("Weight");
        table.getRow(0).getCell(2).setText("Packages");

        table.getRow(1).getCell(0).setText("${goods.description}");
        table.getRow(1).getCell(1).setText("${goods.weight}");
        table.getRow(1).getCell(2).setText("${goods.packages}");

        List<Map<String, Object>> goods = new ArrayList<>();
        goods.add(item("Widget A", "12,500 KGS", "120 CARTONS"));
        goods.add(item("Widget B", "8,200 KGS", "80 CARTONS"));
        goods.add(item("Widget C", "3,300 KGS", "30 CARTONS"));
        Map<String, Object> data = new HashMap<>();
        data.put("goods", goods);

        TableRowExpander.expand(doc, data);
        PlaceholderReplacer.replace(doc, data);

        XWPFTable result = doc.getTables().get(0);
        assertEquals(4, result.getRows().size(), "表格行数 = 表头 1 + 货物 3");
        assertEquals("Widget A", result.getRow(1).getCell(0).getText(), "第1行货物");
        assertEquals("Widget B", result.getRow(2).getCell(0).getText(), "第2行货物");
        assertEquals("Widget C", result.getRow(3).getCell(0).getText(), "第3行货物");
        doc.close();
    }


    @Test
    public void testPdfFormattingAndNewline() throws Exception {
        XWPFDocument doc = new XWPFDocument();

        XWPFRun r1 = doc.createParagraph().createRun();
        r1.setFontFamily("宋体"); r1.setFontSize(12); r1.setText("SONGTI12");

        XWPFRun r2 = doc.createParagraph().createRun();
        r2.setFontFamily("黑体"); r2.setFontSize(20); r2.setText("HEITI20");


        doc.createParagraph().createRun().setText("VALUE:${multiline}");

        Path tpl = OUT.resolve("format-template.docx");
        Path pdf = OUT.resolve("format-test.pdf");
        writeDocx(doc, tpl);

        Map<String, Object> data = new HashMap<>();
        data.put("multiline", "LINE-ONE\nLINE-TWO");
        new WordToPdfGenerator().generate(tpl, pdf, data);

        assertTrue(Files.size(pdf) > 0, "PDF 非空");

        FontProbe probe = new FontProbe();
        String text;
        try (PDDocument pd = Loader.loadPDF(pdf.toFile())) {
            text = probe.getText(pd);
        }


        assertTrue(probe.sizes.contains("12.0"), "应含 12pt 文字，实际字号=" + probe.sizes);
        assertTrue(probe.sizes.contains("20.0"), "应含 20pt 文字，实际字号=" + probe.sizes);


        String flat = text.replaceAll("\\s+", "");
        assertTrue(flat.contains("LINE-ONE") && flat.contains("LINE-TWO"),
                "占位符值中的 \\n 应换行，实际文本=" + text);
    }


    @Test
    public void testPdfAutoPagination() throws Exception {
        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("货物明细（自动分页测试）");
        XWPFTable table = doc.createTable(2, 2);
        table.getRow(0).getCell(0).setText("No.");
        table.getRow(0).getCell(1).setText("Description");
        table.getRow(1).getCell(0).setText("${goods.no}");
        table.getRow(1).getCell(1).setText("${goods.desc}");


        List<Map<String, Object>> goods = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("no", String.valueOf(i));
            row.put("desc", "CARGO-ITEM-" + String.format("%02d", i));
            goods.add(row);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("goods", goods);

        Path tpl = OUT.resolve("pagination-template.docx");
        Path pdf = OUT.resolve("pagination-test.pdf");
        writeDocx(doc, tpl);
        new WordToPdfGenerator().generate(tpl, pdf, data);

        String text;
        int pages;
        try (PDDocument pd = Loader.loadPDF(pdf.toFile())) {
            pages = pd.getNumberOfPages();
            text = new PDFTextStripper().getText(pd);
        }
        String flat = text.replaceAll("\\s+", "");

        assertTrue(flat.contains("CARGO-ITEM-01"), "第 1 条货物应存在");
        assertTrue(flat.contains("CARGO-ITEM-40"), "第 40 条货物应存在（不截断）");
        assertTrue(pages >= 2, "40 条货物应自动分页（>=2 页），实际=" + pages + " 页");
        assertTrue(text.contains("货物明细"), "中文应正常显示");
    }


    @Test
    public void testMergeMultiplePdfs() throws Exception {
        Path tpl = OUT.resolve("merge-template.docx");
        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("提单号: ${blNo}");
        writeDocx(doc, tpl);

        List<Map<String, Object>> dataList = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            Map<String, Object> d = new HashMap<>();
            d.put("blNo", "MERGE-" + i);
            dataList.add(d);
        }

        Path merged = OUT.resolve("merged-test.pdf");
        new WordToPdfGenerator().generateAndMerge(tpl, dataList, merged);

        String flat;
        int pages;
        try (PDDocument pd = Loader.loadPDF(merged.toFile())) {
            pages = pd.getNumberOfPages();
            flat = new PDFTextStripper().getText(pd).replaceAll("\\s+", "");
        }
        assertEquals(3, pages, "3 份单页文档合并后应为 3 页");
        assertTrue(flat.contains("MERGE-1") && flat.contains("MERGE-2") && flat.contains("MERGE-3"),
                "三份提单号都应出现在合并结果中");
    }


    @Test
    public void testBundledFontFile() throws Exception {
        Path font = findAnySystemFont();
        Assumptions.assumeTrue(font != null, "本机未找到字体文件，跳过该测试");

        String fontName = "MyBundledFontXYZ";
        Docx4jPdfConverter converter = new Docx4jPdfConverter().setFontFile(fontName, font);

        XWPFDocument doc = new XWPFDocument();
        XWPFRun r = doc.createParagraph().createRun();
        r.setFontFamily(fontName); r.setFontSize(24);
        r.setText("自带字体测试 ABC 中文123");
        Path tpl = OUT.resolve("bundled-font-template.docx");
        Path pdf = OUT.resolve("bundled-font-test.pdf");
        writeDocx(doc, tpl);

        converter.convert(tpl, pdf);
        assertTrue(Files.size(pdf) > 0, "使用自带字体应能正常生成 PDF");


        boolean embedded = false;
        try (PDDocument pd = Loader.loadPDF(pdf.toFile())) {
            for (int i = 0; i < pd.getNumberOfPages(); i++) {
                PDResources res = pd.getPage(i).getResources();
                for (COSName name : res.getFontNames()) {
                    PDFont f = res.getFont(name);
                    PDFontDescriptor d = f.getFontDescriptor();
                    if (d != null && (d.getFontFile() != null || d.getFontFile2() != null
                            || d.getFontFile3() != null)) {
                        embedded = true;
                    }
                }
            }
        }
        assertTrue(embedded, "自带字体应嵌入生成的 PDF");
    }


    @Test
    public void testOutputSuffixGuard() throws Exception {
        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("${blNo}");
        Path tpl = OUT.resolve("suffix-guard-template.docx");
        writeDocx(doc, tpl);

        Map<String, Object> data = new HashMap<>();
        data.put("blNo", "BL-1");


        IllegalArgumentException e1 = assertThrows(IllegalArgumentException.class,
                () -> new WordToPdfGenerator().generateDocx(tpl, OUT.resolve("wrong.pdf"), data));
        assertTrue(e1.getMessage().contains("generate()"),
                "应提示改用 generate(): " + e1.getMessage());


        IllegalArgumentException e2 = assertThrows(IllegalArgumentException.class,
                () -> new WordToPdfGenerator().generate(tpl, OUT.resolve("wrong.docx"), data));
        assertTrue(e2.getMessage().contains("generateDocx()"),
                "应提示改用 generateDocx(): " + e2.getMessage());


        Path ok = OUT.resolve("suffix-guard-ok.pdf");
        new WordToPdfGenerator().generate(tpl, ok, data);
        assertTrue(Files.size(ok) > 0, "扩展名正确时应正常生成 PDF");
    }


    @Test
    public void testTextWatermark() throws Exception {
        Path pdf = buildSimplePdf("wm-basic.pdf", "提单号 ${blNo}", "blNo", "BL-WM-1");
        Path stamped = OUT.resolve("wm-stamped.pdf");


        PdfStamper.stamp(pdf, stamped,
                PdfWatermark.text("CONFIDENTIAL").setFontSize(60).setAlpha(0.15f));

        try (PDDocument pd = Loader.loadPDF(stamped.toFile())) {

            String text = new PDFTextStripper().getText(pd).replaceAll("\\s+", "");
            assertTrue(text.contains("BL-WM-1"), "原有内容不能丢");
            assertTrue(text.contains("CONFIDENTIAL"), "水印文字应能被抽取到（说明真的画上去了）");
            assertEquals(1, pd.getNumberOfPages(), "水印不应改变页数");
        }
    }

    @Test
    public void testChineseWatermark() throws Exception {
        Path pdf = buildSimplePdf("wm-cn-basic.pdf", "提单号 ${blNo}", "blNo", "BL-WM-2");
        Path stamped = OUT.resolve("wm-cn-stamped.pdf");
        try {
            PdfStamper.stamp(pdf, stamped,
                    PdfWatermark.text("内部资料 禁止外传").setFontSize(48).setAlpha(0.12f));
        } catch (java.io.IOException e) {
            Assumptions.assumeTrue(false, "系统没有可用中文字体，跳过中文水印测试: " + e.getMessage());
            return;
        }
        try (PDDocument pd = Loader.loadPDF(stamped.toFile())) {
            String text = new PDFTextStripper().getText(pd).replaceAll("\\s+", "");
            assertTrue(text.contains("内部资料"), "中文水印应能被抽取到");
        }
    }

    /**
     * 定点水印：只在给定坐标各画一个，不铺满整页；坐标、旋转方向都可指定。
     */
    @Test
    public void testWatermarkAtPositions() throws Exception {
        Path pdf = buildSimplePdf("wm-pos-src.pdf", "正文内容", null, null);
        Path stamped = OUT.resolve("wm-pos.pdf");

        PdfStamper.stamp(pdf, stamped, PdfWatermark.text("CONFIDENTIAL").setFontSize(30).setAlpha(0.3f)
                .setRotation(PdfWatermark.DIAGONAL_DOWN)
                .at(0.25f, 0.25f).at(0.75f, 0.75f));

        try (PDDocument pd = Loader.loadPDF(stamped.toFile())) {
            String text = new PDFTextStripper().getText(pd).replaceAll("\\s+", "");
            assertTrue(text.contains("CONFIDENTIAL"), "定点水印文字应能抽到");
            assertTrue(text.contains("正文内容"), "原内容不能丢");

            int hits = PdfTextLocator.findAll(pd, 0, "CONFIDENTIAL").size();
            assertTrue(hits >= 2, "两个定点应各画一个水印，实际命中: " + hits);
        }
    }

    /**
     * 平铺间隔：倍数与 pt 绝对值两种设置都应生效且不改变页数。
     */
    @Test
    public void testWatermarkSpacing() throws Exception {
        Path pdf = buildSimplePdf("wm-gap-src.pdf", "正文内容", null, null);
        Path byRatio = OUT.resolve("wm-gap-ratio.pdf");
        Path byPt = OUT.resolve("wm-gap-pt.pdf");

        PdfStamper.stamp(pdf, byRatio, PdfWatermark.text("CONFIDENTIAL").setFontSize(24)
                .setAlpha(0.15f).setRotation(PdfWatermark.HORIZONTAL).setGapRatio(1.2f, 1.2f));
        PdfStamper.stamp(pdf, byPt, PdfWatermark.text("CONFIDENTIAL").setFontSize(24)
                .setAlpha(0.15f).setRotation(PdfWatermark.HORIZONTAL).setGapPt(120f, 60f));

        for (Path out : new Path[]{byRatio, byPt}) {
            try (PDDocument pd = Loader.loadPDF(out.toFile())) {
                String text = new PDFTextStripper().getText(pd).replaceAll("\\s+", "");
                assertTrue(text.contains("CONFIDENTIAL"), "平铺水印应画上去: " + out);
                assertEquals(1, pd.getNumberOfPages(), "水印不应改变页数");
            }
        }
    }


    @Test
    public void testSealByKeyword() throws Exception {
        Path seal = SampleAssets.createSealPng(OUT.resolve("seal-test.png"));


        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("提单号 ${blNo}");
        XWPFRun br = doc.createParagraph().createRun();
        br.addBreak(BreakType.PAGE);
        br.setText("Signed as Transport Operator:");
        Path tpl = OUT.resolve("seal-template.docx");
        writeDocx(doc, tpl);

        Map<String, Object> data = new HashMap<>();
        data.put("blNo", "BL-SEAL-1");
        Path pdf = OUT.resolve("seal-basic.pdf");
        new WordToPdfGenerator().generate(tpl, pdf, data);

        Path sealed = OUT.resolve("seal-done.pdf");
        PdfStamper.stamp(pdf, sealed, null,
                PdfSeal.of(seal).anchorByText("Signed as Transport Operator").setWidth(100));

        try (PDDocument pd = Loader.loadPDF(sealed.toFile())) {
            assertEquals(2, pd.getNumberOfPages(), "模板应转出 2 页");
            assertFalse(hasRedPixel(pd, 0, 0f, 1f), "第 1 页没有锚定文字，不应盖章");
            assertTrue(hasRedPixel(pd, 1, 0f, 1f), "第 2 页应出现红色印章");
            assertTrue(new PDFTextStripper().getText(pd).replaceAll("\\s+", "")
                            .contains("SignedasTransportOperator"),
                    "盖章不能破坏正文");
        }
    }


    @Test
    public void testSealOccurrence() throws Exception {
        Path seal = SampleAssets.createSealPng(OUT.resolve("seal-occ.png"));


        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("Place and Date of Issue");
        for (int i = 0; i < 18; i++) {
            doc.createParagraph();
        }
        doc.createParagraph().createRun().setText("Place and Date of Issue");
        Path tpl = OUT.resolve("seal-occ-template.docx");
        writeDocx(doc, tpl);

        Path pdf = OUT.resolve("seal-occ.pdf");
        new WordToPdfGenerator().generate(tpl, pdf, new HashMap<>());

        Path first = OUT.resolve("seal-occ-first.pdf");
        PdfStamper.stamp(pdf, first, null,
                PdfSeal.of(seal).anchorByText("Place and Date of Issue").setWidth(60));

        Path last = OUT.resolve("seal-occ-last.pdf");
        PdfStamper.stamp(pdf, last, null,
                PdfSeal.of(seal).anchorByText("Place and Date of Issue")
                        .setOccurrence(-1).setWidth(60));


        try (PDDocument pd = Loader.loadPDF(first.toFile())) {
            assertTrue(hasRedPixelInY(pd, 0, 0f, 0.25f), "默认取第 1 次出现，章应盖在页面上部那处");
            assertFalse(hasRedPixelInY(pd, 0, 0.55f, 0.85f), "不该盖到下半页那处");
        }
        try (PDDocument pd = Loader.loadPDF(last.toFile())) {
            assertTrue(hasRedPixelInY(pd, 0, 0.55f, 0.85f), "occurrence=-1 应盖在本页最后一处");
            assertFalse(hasRedPixelInY(pd, 0, 0f, 0.25f), "不该再盖到页面上部");
        }
    }


    @Test
    public void testSealByPlaceholder() throws Exception {
        Path seal = SampleAssets.createSealPng(OUT.resolve("seal-ph.png"));

        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("提单号 ${blNo}");
        for (int i = 0; i < 18; i++) {
            doc.createParagraph();
        }

        doc.createParagraph().createRun().setText("${seal}");
        Path tpl = OUT.resolve("seal-ph-template.docx");
        writeDocx(doc, tpl);

        Map<String, Object> data = new HashMap<>();
        data.put("blNo", "BL-PH-1");

        Path pdf = OUT.resolve("seal-ph.pdf");
        new WordToPdfGenerator()
                .addSeal(PdfSeal.of(seal).anchorByPlaceholder("${seal}").setWidth(80))
                .generate(tpl, pdf, data);

        try (PDDocument pd = Loader.loadPDF(pdf.toFile())) {
            assertEquals(1, pd.getNumberOfPages());
            assertTrue(hasRedPixelInY(pd, 0, 0.58f, 0.80f), "章应盖在 ${seal} 所在位置（页面中下部）");
            assertFalse(hasRedPixelInY(pd, 0, 0f, 0.12f), "不该盖到页面顶部");
            String text = new PDFTextStripper().getText(pd);
            assertTrue(text.contains("BL-PH-1"), "正文照常填充");
            assertTrue(text.contains(PdfSeal.sentinelOf("seal")),
                    "占位符应被替换成隐形标记（白色文字，肉眼看不出）");
        }
    }

    /**
     * 占位符与其它文字同段（"承运人签章：${seal}"）时，不能把那行文字一起刷白。
     */
    @Test
    public void testSealPlaceholderKeepsSiblingText() throws Exception {
        Path seal = SampleAssets.createSealPng(OUT.resolve("seal-ph2.png"));

        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("运输服务确认单");
        for (int i = 0; i < 14; i++) {
            doc.createParagraph();
        }
        doc.createParagraph().createRun().setText("承运人签章：${seal}");
        Path tpl = OUT.resolve("seal-ph2-template.docx");
        writeDocx(doc, tpl);

        Path pdf = OUT.resolve("seal-ph2.pdf");
        new WordToPdfGenerator()

                .addSeal(PdfSeal.of(seal).anchorByPlaceholder("seal")
                        .setPlacement(PdfSeal.Placement.RIGHT).setWidth(70))
                .generate(tpl, pdf, new HashMap<>());

        try (PDDocument pd = Loader.loadPDF(pdf.toFile())) {
            assertEquals(1, pd.getNumberOfPages());
            assertTrue(hasDarkPixel(pd, 0, 0f, 0.30f, 0.20f, 0.75f),
                    "同一段里的“承运人签章：”应保持黑色可见，不能被隐形标记带白");
            assertTrue(new PDFTextStripper().getText(pd).contains("承运人签章"),
                    "原文字不能被删掉");
        }
    }

    /**
     * 占位符锚定的印章：数据里给了值，值要照常显示，且章盖在占位符原位、不受段末文字影响。
     */
    @Test
    public void testSealPlaceholderShowsValueAndStaysInPlace() throws Exception {
        Path seal = SampleAssets.createSealPng(OUT.resolve("seal-ph-value.png"));

        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("提单确认单");
        for (int i = 0; i < 16; i++) {
            doc.createParagraph();
        }

        doc.createParagraph().createRun().setText("承运人签章：${seal} 本行尾部还有说明文字占位。");
        Path tpl = OUT.resolve("seal-ph-value-template.docx");
        writeDocx(doc, tpl);

        Map<String, Object> data = new HashMap<>();
        data.put("seal", "张三");

        Path pdf = OUT.resolve("seal-ph-value.pdf");
        new WordToPdfGenerator()
                .addSeal(PdfSeal.of(seal).anchorByPlaceholder("seal").setWidth(70))
                .generate(tpl, pdf, data);

        String text = new PDFTextStripper().getText(Loader.loadPDF(pdf.toFile()));
        assertTrue(text.contains("张三"), "给了值就应该把值填充进去，实际文本: " + text);
        assertTrue(text.contains(PdfSeal.sentinelOf("seal")), "应保留隐形定位标记");
        assertTrue(text.contains("本行尾部还有说明文字"), "占位符之后的文字不能被吞掉");


        try (PDDocument pd = Loader.loadPDF(pdf.toFile())) {
            PdfTextLocator.Box marker = PdfTextLocator.find(pd, 0, PdfSeal.sentinelOf("seal"));
            assertNotNull(marker, "应能定位到隐形标记");
            PdfTextLocator.Box tail = PdfTextLocator.find(pd, 0, "本行尾部还有说明文字");
            assertNotNull(tail, "应能定位到段末文字");
            assertTrue(marker.centerX() < tail.centerX(),
                    "标记应在段末文字之前（章盖在占位符原位而非段末）: "
                            + marker.centerX() + " vs " + tail.centerX());
            PdfTextLocator.Box endMarker = PdfTextLocator.find(pd, 0, PdfSeal.endSentinelOf("seal"));
            PdfTextLocator.Box value = PdfTextLocator.find(pd, 0, "张三");
            assertNotNull(endMarker, "应有值右边界标记");
            assertNotNull(value, "应能定位到填充值");
            float[] red = redPixelBounds(pd, 0);
            float valueCenterX = (marker.right + endMarker.left) / 2f;
            assertEquals(valueCenterX, value.centerX(), 3f, "左右标记应恰好包住填充值");


            assertEquals(marker.left, red[0], 2.5f,
                    "可见章左边缘应与标记左边缘对齐: " + marker.left + " vs " + red[0]);
            assertEquals(marker.left + 63f / 2f, red[2], 2.5f, "可见章中心应在标记左侧起半个章宽处");
            assertEquals(marker.centerY(), red[3], 6f, "章纵向仍以标记中心对齐");
        }
    }

    /**
     * 占位符独占一段、给了值时，章仍盖在占位符那一行（值所在处），不因值的出现而偏移。
     */
    @Test
    public void testSealPlaceholderValueKeepsSealOnPlaceholderLine() throws Exception {
        Path seal = SampleAssets.createSealPng(OUT.resolve("seal-ph-value2.png"));

        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("确认单");
        for (int i = 0; i < 18; i++) {
            doc.createParagraph();
        }
        doc.createParagraph().createRun().setText("签章：${seal}");
        Path tpl = OUT.resolve("seal-ph-value2-template.docx");
        writeDocx(doc, tpl);

        Map<String, Object> data = new HashMap<>();
        data.put("seal", "李四");
        Path pdf = OUT.resolve("seal-ph-value2.pdf");
        new WordToPdfGenerator()
                .addSeal(PdfSeal.of(seal).anchorByPlaceholder("seal").setWidth(70))
                .generate(tpl, pdf, data);

        assertTrue(new PDFTextStripper().getText(Loader.loadPDF(pdf.toFile())).contains("李四"),
                "值应显示");
        try (PDDocument pd = Loader.loadPDF(pdf.toFile())) {
            assertTrue(hasRedPixelInY(pd, 0, 0.58f, 0.85f),
                    "章应盖在占位符所在行（页面中下部），不能偏到别处");
        }
    }


    @Test
    public void testPerforationSeal() throws Exception {
        Path seal = SampleAssets.createSealPng(OUT.resolve("seal-perf.png"));

        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("第 1 页内容");
        XWPFRun br = doc.createParagraph().createRun();
        br.addBreak(BreakType.PAGE);
        br.setText("第 2 页内容");
        Path tpl = OUT.resolve("perf-template.docx");
        writeDocx(doc, tpl);

        Path pdf = OUT.resolve("perf-basic.pdf");
        new WordToPdfGenerator().generate(tpl, pdf, new HashMap<>());

        Path sealed = OUT.resolve("perf-done.pdf");
        PdfStamper.stamp(pdf, sealed, null,
                PdfSeal.of(seal).setWidth(140).perforation());

        try (PDDocument pd = Loader.loadPDF(sealed.toFile())) {
            assertEquals(2, pd.getNumberOfPages());
            assertTrue(hasRedPixel(pd, 0, 0.8f, 1f), "第 1 页右侧应露出骑缝章的一片");
            assertTrue(hasRedPixel(pd, 1, 0.8f, 1f), "第 2 页右侧应露出骑缝章的一片");
            assertFalse(hasRedPixel(pd, 0, 0f, 0.5f), "骑缝章不应该盖到页面中间");
        }
    }


    @Test
    public void testGeneratorAutoStamp() throws Exception {
        Path seal = SampleAssets.createSealPng(OUT.resolve("seal-auto.png"));

        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("提单号 ${blNo} / Signed as Transport Operator");
        Path tpl = OUT.resolve("auto-stamp-template.docx");
        writeDocx(doc, tpl);

        Map<String, Object> data = new HashMap<>();
        data.put("blNo", "BL-AUTO-1");

        Path pdf = OUT.resolve("auto-stamp.pdf");
        new WordToPdfGenerator()

                .setWatermark(PdfWatermark.text("WM-AUTO").setFontSize(40)
                        .setAlpha(0.25f).setRotation(0))
                .addSeal(PdfSeal.of(seal).anchorByText("Signed as Transport Operator").setWidth(90))
                .generate(tpl, pdf, data);

        try (PDDocument pd = Loader.loadPDF(pdf.toFile())) {
            String text = new PDFTextStripper().getText(pd).replaceAll("\\s+", "");
            assertTrue(text.contains("BL-AUTO-1"), "占位符应正常替换");
            assertTrue(text.contains("WM-AUTO"), "生成时应自动叠加水印");
            assertTrue(hasRedPixel(pd, 0, 0f, 1f), "生成时应自动盖电子章");
        }
    }


    private static Map<String, Object> item(String desc, String weight, String packages) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("description", desc);
        m.put("weight", weight);
        m.put("packages", packages);
        return m;
    }

        /** 造一个只有一段文字的 docx 并转成 PDF，返回 PDF 路径。 */
    private static Path buildSimplePdf(String fileName, String paragraphText, String key, String value)
            throws Exception {
        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText(paragraphText);
        Path tpl = OUT.resolve(fileName.replace(".pdf", "-template.docx"));
        writeDocx(doc, tpl);
        Map<String, Object> data = new HashMap<>();
        if (key != null) {
            data.put(key, value);
        }
        Path pdf = OUT.resolve(fileName);
        new WordToPdfGenerator().generate(tpl, pdf, data);
        return pdf;
    }

    /**
     * 渲染某页并检查指定横向区间（0~1 比例）内有没有红色像素，用来判断印章是否真的画上去了。
     */
    private static boolean hasRedPixel(PDDocument doc, int pageIndex, float fromX, float toX)
            throws java.io.IOException {
        BufferedImage img = new PDFRenderer(doc).renderImageWithDPI(pageIndex, 72);
        int x0 = Math.max(0, (int) (img.getWidth() * fromX));
        int x1 = Math.min(img.getWidth(), (int) (img.getWidth() * toX));
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = x0; x < x1; x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                if (r > 140 && g < 90 && b < 90) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 红色印章像素边界，返回 PDF 页面坐标（原点左下，单位 pt）： [left, right, centerX, centerY, bottom, top]。
     */
    private static float[] redPixelBounds(PDDocument doc, int pageIndex) throws java.io.IOException {
        BufferedImage img = new PDFRenderer(doc).renderImageWithDPI(pageIndex, 144);
        int minX = Integer.MAX_VALUE, maxX = -1, minY = Integer.MAX_VALUE, maxY = -1;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                if (r > 140 && g < 90 && b < 90) {
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                    minY = Math.min(minY, y);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        assertTrue(maxX >= 0, "页面应渲染出红色印章");
        float scale = doc.getPage(pageIndex).getMediaBox().getHeight() / img.getHeight();
        float left = minX * scale;
        float right = (maxX + 1) * scale;
        float bottom = (img.getHeight() - maxY - 1) * scale;
        float top = (img.getHeight() - minY) * scale;
        return new float[]{left, right, (left + right) / 2f, (bottom + top) / 2f, bottom, top};
    }

        /** 在页面纵向某个比例区间里找红色像素（fromY=0 是页面顶端，1 是底端）。 */
    private static boolean hasRedPixelInY(PDDocument doc, int pageIndex, float fromY, float toY)
            throws java.io.IOException {
        BufferedImage img = new PDFRenderer(doc).renderImageWithDPI(pageIndex, 72);
        int y0 = Math.max(0, (int) (img.getHeight() * fromY));
        int y1 = Math.min(img.getHeight(), (int) (img.getHeight() * toY));
        for (int y = y0; y < y1; y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                if (r > 140 && g < 90 && b < 90) {
                    return true;
                }
            }
        }
        return false;
    }

        /** 在页面某一矩形区域里找接近黑色的像素（文字是否可见）。 */
    private static boolean hasDarkPixel(PDDocument doc, int pageIndex,
                                        float fromX, float toX, float fromY, float toY)
            throws java.io.IOException {
        BufferedImage img = new PDFRenderer(doc).renderImageWithDPI(pageIndex, 100);
        int x0 = Math.max(0, (int) (img.getWidth() * fromX));
        int x1 = Math.min(img.getWidth(), (int) (img.getWidth() * toX));
        int y0 = Math.max(0, (int) (img.getHeight() * fromY));
        int y1 = Math.min(img.getHeight(), (int) (img.getHeight() * toY));
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                if (r < 90 && g < 90 && b < 90) {
                    return true;
                }
            }
        }
        return false;
    }


        /** 生成一张自签测试证书，返回路径。 */
    private static Path testCert() throws Exception {
        Files.createDirectories(OUT);
        Path p12 = OUT.resolve("signer-test.p12");
        if (!Files.isRegularFile(p12)) {
            TestCertificates.createP12(p12, "测试签署人");
        }
        return p12;
    }

    @Test
    public void testDigitalSignatureInvisible() throws Exception {
        Path pdf = buildSimplePdf("ds-plain.pdf", "承运人确认：同意装船", null, null);
        Path signed = OUT.resolve("ds-signed.pdf");

        PdfDigitalSignature.ofPkcs12(testCert(), TestCertificates.DEFAULT_PASSWORD)
                .setName("测试签署人")
                .setReason("承运人确认")
                .setLocation("Chongqing")
                .sign(pdf, signed);

        assertEquals(1, PdfSignatureVerifier.count(signed), "应写入 1 个签名");
        PdfSignatureVerifier.SignatureInfo info = PdfSignatureVerifier.verify(signed, 0);
        assertTrue(info.isIntegrityValid(), "签名应通过验签: " + info.getError());
        assertTrue(info.isCoversWholeFile(), "ByteRange 应覆盖到文件末尾");
        assertFalse(info.isTrusted(), "自签证书不该被当作受信任证书");
        assertEquals("测试签署人", info.getSignerName());
        assertEquals("承运人确认", info.getReason());
        assertTrue(info.getContentLength() > 0, "应记录被签名内容的长度");
        assertTrue(Files.size(signed) > Files.size(pdf), "带签名的文件应比原文件大");

        assertFalse(PdfSignatureVerifier.isSigned(pdf), "签名输出到新文件，原文件不该被签");
    }

    @Test
    public void testSignatureDetectsTampering() throws Exception {
        Path pdf = buildSimplePdf("ds-tamper-src.pdf", "原始内容：一百箱机械配件", null, null);
        Path signed = OUT.resolve("ds-tamper-signed.pdf");
        PdfDigitalSignature.ofPkcs12(testCert(), TestCertificates.DEFAULT_PASSWORD)
                .setName("测试签署人").sign(pdf, signed);
        assertTrue(PdfSignatureVerifier.verify(signed, 0).isIntegrityValid());

        Path bad = OUT.resolve("ds-tamper-broken.pdf");
        flipOneByte(signed, bad);

        PdfSignatureVerifier.SignatureInfo broken = PdfSignatureVerifier.verify(bad, 0);
        assertFalse(broken.isIntegrityValid(), "改一个字节后验签必须失败");
        assertNotNull(broken.getError(), "失败时要给出原因");
        assertTrue(broken.getVerdict().contains("无效"), "结论应为无效: " + broken.getVerdict());
    }

    @Test
    public void testVisibleSignatureOnAnchoredText() throws Exception {
        Path pdf = buildSimplePdf("ds-visible.pdf",
                "Signed as Transport Operator: 张三", null, null);
        Path seal = OUT.resolve("ds-seal.png");
        if (!Files.isRegularFile(seal)) {
            SampleAssets.createSealPng(seal);
        }
        Path signed = OUT.resolve("ds-visible-signed.pdf");

        PdfDigitalSignature.ofPkcs12(testCert(), TestCertificates.DEFAULT_PASSWORD)
                .setName("测试签署人")
                .setVisibleImage(seal)
                .anchorByText("Signed as Transport Operator:")
                .setAnchorPlacement(PdfSeal.Placement.RIGHT)
                .setSize(110, 110)
                .sign(pdf, signed);

        assertTrue(PdfSignatureVerifier.verify(signed, 0).isIntegrityValid(), "可见签名同样要能验签通过");
        try (PDDocument doc = Loader.loadPDF(signed.toFile())) {
            assertEquals(1, doc.getSignatureFields().size(), "应创建 1 个可见签名域");
            assertTrue(hasRedPixel(doc, 0, 0.2f, 1f), "页面上应出现红色印章外观");
        }
        List<PdfSignatureField.FieldInfo> fields = PdfSignatureField.list(signed);
        assertEquals(1, fields.size());
        assertTrue(fields.get(0).isSigned(), "签名域应处于已签署状态");
    }

    @Test
    public void testGeneratorAutoSign() throws Exception {
        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText("提单 ${blNo}，承运人确认。");
        Path tpl = OUT.resolve("ds-gen-template.docx");
        writeDocx(doc, tpl);
        Map<String, Object> data = new HashMap<>();
        data.put("blNo", "BL-2026-0001");
        Path pdf = OUT.resolve("ds-gen.pdf");

        new WordToPdfGenerator()
                .setWatermark(PdfWatermark.text("内部资料").setFontSize(40).setAlpha(0.08f))
                .setDigitalSignature(PdfDigitalSignature
                        .ofPkcs12(testCert(), TestCertificates.DEFAULT_PASSWORD)
                        .setReason("生成即签"))
                .generate(tpl, pdf, data);

        assertTrue(PdfSignatureVerifier.isSigned(pdf), "生成器应自动完成数字签名");
        PdfSignatureVerifier.SignatureInfo info = PdfSignatureVerifier.verify(pdf, 0);
        assertTrue(info.isIntegrityValid(), "水印之后再签名，验签应通过: " + info.getError());
        assertTrue(info.isCoversWholeFile());
    }

    @Test
    public void testStampingSignedPdfRejected() throws Exception {
        Path pdf = buildSimplePdf("ds-reject-src.pdf", "已签署的单据", null, null);
        Path signed = OUT.resolve("ds-reject-signed.pdf");
        PdfDigitalSignature.ofPkcs12(testCert(), TestCertificates.DEFAULT_PASSWORD)
                .setName("测试签署人").sign(pdf, signed);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () ->
                        PdfStamper.stamp(signed, OUT.resolve("ds-reject-out.pdf"),
                                PdfWatermark.text("补个水印")),
                "对已签名 PDF 盖章必须被拒绝");
        assertTrue(ex.getMessage().contains("数字签名"), "错误信息应说清原因: " + ex.getMessage());
    }

    @Test
    public void testEmptySignatureFieldForThirdParty() throws Exception {
        Path pdf = buildSimplePdf("ds-field-src.pdf", "签署区", null, null);
        Path out = OUT.resolve("ds-field.pdf");

        PdfSignatureField.create(pdf, out, 0, 100, 100, 120, 120, "ShipperSeal");

        List<PdfSignatureField.FieldInfo> fields = PdfSignatureField.list(out);
        assertEquals(1, fields.size(), "应创建 1 个空签名域");
        assertEquals("ShipperSeal", fields.get(0).getName());
        assertEquals(0, fields.get(0).getPageIndex());
        assertFalse(fields.get(0).isSigned(), "空签名域不该是已签署状态");
        assertFalse(PdfSignatureVerifier.isSigned(out), "空签名域不等于已签名");
    }

    @Test
    public void testExternalSignatureProvider() throws Exception {
        Path pdf = buildSimplePdf("ds-ext-src.pdf", "第三方签署服务", null, null);
        Path signed = OUT.resolve("ds-external.pdf");
        Path p12 = testCert();


        PdfDigitalSignature.ofExternal(content -> TestCertificates.cms(p12, content))
                .setName("第三方签署服务")
                .setReason("平台代签")
                .sign(pdf, signed);

        PdfSignatureVerifier.SignatureInfo info = PdfSignatureVerifier.verify(signed, 0);
        assertTrue(info.isIntegrityValid(), "外部回调签名应能验签通过: " + info.getError());
        assertEquals("第三方签署服务", info.getSignerName());
        assertEquals("平台代签", info.getReason());
    }

        /** 用测试证书把一份 PDF 字节签掉，模拟"远程平台代签"那一侧。 */
    private static byte[] signBytesWith(byte[] pdf, String signerName) throws Exception {
        Path in = Files.createTempFile("ops-in-", ".pdf");
        Path out = Files.createTempFile("ops-out-", ".pdf");
        try {
            Files.write(in, pdf);
            PdfDigitalSignature.ofPkcs12(testCert(), TestCertificates.DEFAULT_PASSWORD)
                    .setName(signerName)
                    .sign(in, out);
            return Files.readAllBytes(out);
        } finally {
            Files.deleteIfExists(in);
            Files.deleteIfExists(out);
        }
    }


    @Test
    public void testContentCmsScheme() throws Exception {
        Path pdf = buildSimplePdf("ops-cms-src.pdf", "方案A：传内容返CMS", null, null);
        Path signed = OUT.resolve("ops-cms.pdf");
        String[] seenDigest = new String[1];
        int[] seenLength = new int[1];


        PdfDigitalSignature.ofContentCms((content, digest) -> {
            seenDigest[0] = digest;
            seenLength[0] = content.length;
            return TestCertificates.cms(testCert(), content);
        })
                .setDigestAlgorithm("SHA-256")
                .setName("平台代签")
                .setReason("传内容返CMS")
                .sign(pdf, signed);

        assertEquals("SHA-256", seenDigest[0], "回调应收到我们指定的摘要算法");
        assertTrue(seenLength[0] > 0, "回调应收到待签内容");
        PdfSignatureVerifier.SignatureInfo info = PdfSignatureVerifier.verify(signed, 0);
        assertTrue(info.isIntegrityValid(), "传内容返 CMS 的签名应通过验签: " + info.getError());
        assertEquals("平台代签", info.getSignerName());
        assertEquals("传内容返CMS", info.getReason());
        assertTrue(info.isCoversWholeFile(), "ByteRange 应覆盖全文");
    }


    @Test
    public void testPdfToPdfRemoteSignService() throws Exception {
        Path pdf = buildSimplePdf("ops-remote-src.pdf", "方案B：传PDF返PDF", null, null);
        Path signed = OUT.resolve("ops-remote.pdf");
        int[] received = new int[1];

        PdfRemoteSigner.Result result = PdfRemoteSigner.sign(pdf, signed, bytes -> {
            received[0] = bytes.length;
            return signBytesWith(bytes, "远程签章平台");
        });

        assertEquals(Files.size(pdf), received[0], "服务应收到完整原始 PDF");
        assertTrue(result.isVerified(), "返回的 PDF 应验签通过");
        assertEquals("远程签章平台", result.getLatest().getSignerName());
        assertTrue(result.getVerdict().contains("有效"), "结论: " + result.getVerdict());
        assertTrue(Files.isRegularFile(signed));
        assertTrue(PdfSignatureVerifier.isSigned(signed), "落盘的文件应是已签名状态");
    }

    @Test
    public void testRemoteServiceRejectsBadResponse() throws Exception {
        Path pdf = buildSimplePdf("ops-remote-bad.pdf", "平台异常返回", null, null);
        Path out = OUT.resolve("ops-remote-bad-out.pdf");
        byte[] original = Files.readAllBytes(pdf);


        IOException same = assertThrows(IOException.class, () ->
                PdfRemoteSigner.sign(pdf, out, bytes -> bytes));
        assertTrue(same.getMessage().contains("没有做任何签署"), same.getMessage());


        IOException html = assertThrows(IOException.class, () ->
                PdfRemoteSigner.sign(original, bytes -> "<html>500 error</html>".getBytes()));
        assertTrue(html.getMessage().contains("不是 PDF"), html.getMessage());


        byte[] signed = signBytesWith(original, "平台");
        Path signedTmp = Files.createTempFile("ops-signed-", ".pdf");
        Path brokenTmp = Files.createTempFile("ops-broken-", ".pdf");
        byte[] broken;
        try {
            Files.write(signedTmp, signed);
            flipOneByte(signedTmp, brokenTmp);
            broken = Files.readAllBytes(brokenTmp);
        } finally {
            Files.deleteIfExists(signedTmp);
            Files.deleteIfExists(brokenTmp);
        }
        IOException tampered = assertThrows(IOException.class, () ->
                PdfRemoteSigner.sign(original, bytes -> broken));
        assertTrue(tampered.getMessage().contains("验签失败"), tampered.getMessage());


        assertFalse(Files.exists(out), "失败时不该产出文件");
    }

    @Test
    public void testRemoteServiceAllowsVisualOnlyStamp() throws Exception {
        Path pdf = buildSimplePdf("ops-remote-visual.pdf", "只盖图片章的平台", null, null);
        byte[] original = Files.readAllBytes(pdf);


        PdfRemoteSigner.Result result = PdfRemoteSigner.sign(original, bytes -> {
            Path tmp = Files.createTempFile("ops-visual-", ".pdf");
            try {
                Files.write(tmp, bytes);
                PdfStamper.stamp(tmp, tmp, PdfWatermark.text("已验"));
                return Files.readAllBytes(tmp);
            } finally {
                Files.deleteIfExists(tmp);
            }
        }, false);

        assertFalse(result.isVerified(), "没有数字签名时 isVerified 应为 false");
        assertEquals("未签名", result.getVerdict());
        assertTrue(result.getSize() > 0, "仍然应返回处理后的 PDF 字节");
    }


    @Test
    public void testSelfSignedScheme() throws Exception {
        Path pdf = buildSimplePdf("ops-selfsrc.pdf", "方案C：本地自签名", null, null);
        Path signed = OUT.resolve("ops-selfsigned.pdf");

        PdfDigitalSignature.ofSelfSigned("临时签署人")
                .setReason("本地联调")
                .sign(pdf, signed);

        PdfSignatureVerifier.SignatureInfo info = PdfSignatureVerifier.verify(signed, 0);
        assertTrue(info.isIntegrityValid(), "自签证书也要能验签通过: " + info.getError());
        assertFalse(info.isTrusted(), "自签证书不该被当作受信任证书");
        assertTrue(info.getSignerName().contains("临时签署人"), "签署人应取自证书 CN: " + info.getSignerName());
        assertTrue(info.getSubject().contains("CN=临时签署人"), info.getSubject());
    }

    /**
     * 方案 C 补充：自签证书同样可以盖图片印章（可见签名）。
     */
    @Test
    public void testSelfSignedWithVisibleSeal() throws Exception {
        Path pdf = buildSimplePdf("ops-self-visible-src.pdf",
                "Signed as Transport Operator: 王五", null, null);
        Path seal = OUT.resolve("ops-self-seal.png");
        if (!Files.isRegularFile(seal)) {
            SampleAssets.createSealPng(seal);
        }
        Path signed = OUT.resolve("ops-self-signed-visible.pdf");

        PdfDigitalSignature.ofSelfSigned("自签盖章人")
                .setReason("本地自签+图片章")
                .setVisibleImage(seal)
                .anchorByText("Signed as Transport Operator:")
                .setAnchorPlacement(PdfSeal.Placement.RIGHT)
                .setSize(110, 110)
                .sign(pdf, signed);

        PdfSignatureVerifier.SignatureInfo info = PdfSignatureVerifier.verify(signed, 0);
        assertTrue(info.isIntegrityValid(), "自签+图片章也要能验签通过: " + info.getError());
        assertFalse(info.isTrusted(), "自签证书不该被当作受信任证书");
        try (PDDocument doc = Loader.loadPDF(signed.toFile())) {
            assertEquals(1, doc.getSignatureFields().size(), "应创建 1 个可见签名域");
            assertTrue(hasRedPixel(doc, 0, 0.2f, 1f), "页面上应出现红色印章外观");
        }
        List<PdfSignatureField.FieldInfo> fields = PdfSignatureField.list(signed);
        assertTrue(fields.get(0).isSigned(), "签名域应处于已签署状态");
    }

    @Test
    public void testSignatureFieldByText() throws Exception {
        Path pdf = buildSimplePdf("ops-field-text.pdf", "Signed as Transport Operator: 张三", null, null);
        Path out = OUT.resolve("ops-field-text-out.pdf");

        PdfSignatureField.createByText(pdf, out, "Signed as Transport Operator:",
                PdfSeal.Placement.RIGHT, 110, 110, "ShipperSeal");

        List<PdfSignatureField.FieldInfo> fields = PdfSignatureField.list(out);
        assertEquals(1, fields.size());
        PdfSignatureField.FieldInfo field = fields.get(0);
        assertEquals("ShipperSeal", field.getName());
        assertEquals(0, field.getPageIndex());
        assertEquals(110f, field.getWidth(), 0.5f);
        assertFalse(field.isSigned(), "预留的域还没签");

        assertTrue(field.getX() > 72f, "签名域应在文字右侧，实际 x=" + field.getX());
    }

        /** 把 PDF 里某处的一个 bit 翻掉，模拟被篡改。 */
    private static void flipOneByte(Path source, Path target) throws Exception {
        byte[] bytes = Files.readAllBytes(source);
        String text = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        int at = text.indexOf("stream");
        int pos = at >= 0 && at + 60 < bytes.length ? at + 60 : bytes.length / 2;
        bytes[pos] = (byte) (bytes[pos] ^ 0x01);
        Files.write(target, bytes);
    }

    private static void writeDocx(XWPFDocument doc, Path path) throws Exception {
        Files.createDirectories(path.toAbsolutePath().getParent());
        try (OutputStream os = Files.newOutputStream(path)) {
            doc.write(os);
        }
        doc.close();
    }

        /** 跨平台找一个系统字体文件，仅用于自带字体测试。 */
    private static Path findAnySystemFont() {
        String os = System.getProperty("os.name", "").toLowerCase();
        List<Path> dirs = new ArrayList<>();
        if (os.contains("win")) {
            String win = System.getenv("WINDIR");
            if (win != null) dirs.add(Paths.get(win, "Fonts"));
        } else if (os.contains("mac")) {
            dirs.add(Paths.get("/System/Library/Fonts"));
            dirs.add(Paths.get("/Library/Fonts"));
        } else {
            dirs.add(Paths.get("/usr/share/fonts"));
        }
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> s = Files.walk(dir, 2)) {
                Optional<Path> f = s.filter(Files::isRegularFile).filter(p -> {
                    String n = p.getFileName().toString().toLowerCase();
                    return n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc");
                }).findFirst();
                if (f.isPresent()) return f.get();
            } catch (Exception ignored) {            }
        }
        return null;
    }

        /** 解析 PDF 时收集用到的字体名和字号。 */
    private static class FontProbe extends PDFTextStripper {
        final Set<String> fonts = new TreeSet<>();
        final Set<String> sizes = new TreeSet<>();

        @Override
        protected void writeString(String text, List<TextPosition> positions) throws java.io.IOException {
            for (TextPosition p : positions) {
                if (p.getFont() != null) fonts.add(p.getFont().getName());
                sizes.add(String.format("%.1f", p.getFontSizeInPt()));
            }
            super.writeString(text, positions);
        }
    }

        /** 不依赖 JUnit 引擎也能直接跑：手动依次执行所有测试。 */
    public static void main(String[] args) throws Exception {
        Files.createDirectories(OUT);
        TemplateProcessingTest t = new TemplateProcessingTest();


        t.testPlaceholderReplacement();       System.out.println("[OK] 占位符替换（跨 Run）");
        t.testCaseInsensitiveKeyFallback();   System.out.println("[OK] key 大小写容错");
        t.testJsonDataInput();                System.out.println("[OK] JSON 字符串/对象输入");
        t.testTrimTrailingEmptyParagraphs();  System.out.println("[OK] 清理末尾空段落");
        t.testTableRowExpansion();            System.out.println("[OK] 表格行自动展开");
        t.testPdfFormattingAndNewline();      System.out.println("[OK] 字体/字号/换行");
        t.testPdfAutoPagination();            System.out.println("[OK] PDF 自动分页不截断");
        t.testMergeMultiplePdfs();            System.out.println("[OK] 多 PDF 合并");
        t.testBundledFontFile();              System.out.println("[OK] 业务自带字体文件");
        t.testOutputSuffixGuard();            System.out.println("[OK] 输出扩展名校验");


        t.testTextWatermark();                System.out.println("[OK] 文字水印");
        t.testChineseWatermark();             System.out.println("[OK] 中文水印");
        t.testWatermarkAtPositions();         System.out.println("[OK] 定点水印（坐标+方向）");
        t.testWatermarkSpacing();             System.out.println("[OK] 水印间隔（倍数/pt）");
        t.testSealByKeyword();                System.out.println("[OK] 关键词锚定盖章");
        t.testSealOccurrence();               System.out.println("[OK] 同一关键词第 N 次出现盖章");
        t.testSealByPlaceholder();            System.out.println("[OK] 占位符锚定盖章");
        t.testSealPlaceholderKeepsSiblingText(); System.out.println("[OK] 占位符章不误伤同行文字");
        t.testSealPlaceholderShowsValueAndStaysInPlace(); System.out.println("[OK] 占位符章：值照常显示且不盖偏");
        t.testSealPlaceholderValueKeepsSealOnPlaceholderLine(); System.out.println("[OK] 占位符章：给值仍盖在原位行");
        t.testPerforationSeal();              System.out.println("[OK] 骑缝章");
        t.testGeneratorAutoStamp();           System.out.println("[OK] 生成时自动叠加水印印章");


        t.testDigitalSignatureInvisible();    System.out.println("[OK] 不可见数字签名");
        t.testSignatureDetectsTampering();    System.out.println("[OK] 篡改检测");
        t.testVisibleSignatureOnAnchoredText(); System.out.println("[OK] 可见签名（关键词锚定图片章）");
        t.testGeneratorAutoSign();            System.out.println("[OK] 生成时自动签名（水印后再签）");
        t.testStampingSignedPdfRejected();    System.out.println("[OK] 已签名 PDF 拒绝再盖章");
        t.testEmptySignatureFieldForThirdParty(); System.out.println("[OK] 预留空签名域");
        t.testExternalSignatureProvider();    System.out.println("[OK] 外部回调签名");
        t.testSignatureFieldByText();         System.out.println("[OK] 按文字预留签名域");


        t.testContentCmsScheme();             System.out.println("[OK] 方案A：传内容返 CMS");
        t.testPdfToPdfRemoteSignService();    System.out.println("[OK] 方案B：传 PDF 返 PDF");
        t.testRemoteServiceRejectsBadResponse(); System.out.println("[OK] 方案B：平台异常返回校验");
        t.testRemoteServiceAllowsVisualOnlyStamp(); System.out.println("[OK] 方案B：只盖图片章的返回");
        t.testSelfSignedScheme();             System.out.println("[OK] 方案C：现场自签名");
        t.testSelfSignedWithVisibleSeal();    System.out.println("[OK] 方案C：自签名 + 图片章");

        System.out.println("全部测试通过。产物目录: " + OUT.toAbsolutePath());
    }
}
