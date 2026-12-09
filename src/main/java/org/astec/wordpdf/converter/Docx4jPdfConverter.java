/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.converter;

import org.docx4j.Docx4J;
import org.docx4j.fonts.IdentityPlusMapper;
import org.docx4j.fonts.Mapper;
import org.docx4j.fonts.PhysicalFont;
import org.docx4j.fonts.PhysicalFonts;
import org.docx4j.openpackaging.exceptions.Docx4JException;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 纯 Java 的 DOCX -> PDF 转换器，基于 docx4j + Apache FOP。
 */
public class Docx4jPdfConverter implements PdfConverter {

        /** 是否已完成系统字体扫描（全局只做一次，扫描较慢） */
    private static final AtomicBoolean FONTS_DISCOVERED = new AtomicBoolean(false);

    private static volatile boolean warmedUp = false;

        /** 中文常见字体别名：Word 文档里的字体名 -> 系统实际字体名（可多个候选） */
    private static final Map<String, String[]> CN_FONT_ALIASES = buildCnAliases();

        /** 用户自定义字体映射：模板字体名 -> 系统/已注册物理字体名 */
    private final Map<String, String> extraMappings = new LinkedHashMap<>();

        /** 业务项目自带的字体文件：模板字体名 -> 字体文件（.ttf/.otf/.ttc） */
    private final Map<String, Path> bundledFontFiles = new LinkedHashMap<>();

        /** 是否自动扫描并映射中文字体，默认 true */
    private boolean autoMapChineseFonts = true;

        /** 是否使用 XSL 兼容模式；默认 false（更快，实测常见提单模板逐像素一致）。 */
    private boolean xslCompatibleMode = false;

    public Docx4jPdfConverter() {}

    /**
     * 预热转换器，把首次转换的 JVM 类初始化、字体扫描、FOP 初始化提前完成。
     */
    public static synchronized void warmUp() throws IOException {
        if (warmedUp) {
            return;
        }
        try {
            Docx4jPdfConverter converter = new Docx4jPdfConverter();
            WordprocessingMLPackage pkg = WordprocessingMLPackage.createPackage();
            pkg.getMainDocumentPart().addParagraphOfText("Word PDF warmup");
            Mapper mapper = converter.buildFontMapper();
            pkg.setFontMapper(mapper);

            for (int flag : new int[]{Docx4J.FLAG_EXPORT_PREFER_NONXSL, Docx4J.FLAG_EXPORT_PREFER_XSL}) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                Docx4J.toPDF(pkg, out, flag);
            }
        } catch (Exception e) {
            throw new IOException("预热 PDF 转换器失败: " + e.getMessage(), e);
        }
        warmedUp = true;
    }

    /**
     * 用真实模板预热，包括该模板涉及的字体、图片和表格排版。
     */
    public static void warmUp(Path templateDocx) throws IOException {
        warmUp();
        if (templateDocx == null || !Files.isRegularFile(templateDocx)) {
            return;
        }
        Path tmp = Files.createTempFile("wordpdf-warmup-", ".pdf");
        try {
            new Docx4jPdfConverter().convert(templateDocx, tmp);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * 是否切换到 XSL 兼容模式。
     */
    public Docx4jPdfConverter setXslCompatibleMode(boolean enable) {
        this.xslCompatibleMode = enable;
        return this;
    }

        /** 是否启用中文字体自动映射。 */
    public Docx4jPdfConverter setAutoMapChineseFonts(boolean enable) {
        this.autoMapChineseFonts = enable;
        return this;
    }

    /**
     * 补充字体映射，例如模板用了特殊字体：
     *
     * @param docFontName Word 模板中设置的字体名
     * @param physicalFontName 系统已安装的物理字体名
     */
    public Docx4jPdfConverter setFontMapping(String docFontName, String physicalFontName) {
        extraMappings.put(docFontName, physicalFontName);
        return this;
    }

    /**
     * 使用业务项目自带的字体文件（字体文件<b>不需要</b>放进本组件 jar）。
     *
     * @param docFontName Word 模板中设置的字体名
     * @param fontFile    字体文件路径（.ttf / .otf / .ttc）
     */
    public Docx4jPdfConverter setFontFile(String docFontName, Path fontFile) {
        if (docFontName == null || docFontName.trim().isEmpty()) {
            throw new IllegalArgumentException("字体名不能为空");
        }
        if (fontFile == null || !Files.isRegularFile(fontFile)) {
            throw new IllegalArgumentException("字体文件不存在: " + fontFile);
        }
        bundledFontFiles.put(docFontName, fontFile.toAbsolutePath());
        return this;
    }

    /**
     * 使用业务项目 classpath 中的字体资源（例如放在 {@code src/main/resources/fonts/xxx.
     *
     * @param docFontName     Word 模板中设置的字体名
     * @param classpathResource classpath 路径，如 {@code fonts/xxx.ttf}（开头不要带 /）
     */
    public Docx4jPdfConverter setFontResource(String docFontName, String classpathResource)
            throws IOException {
        if (classpathResource == null || classpathResource.trim().isEmpty()) {
            throw new IllegalArgumentException("classpath 资源路径不能为空");
        }
        String resource = classpathResource.startsWith("/")
                ? classpathResource.substring(1) : classpathResource;
        URL url = Thread.currentThread().getContextClassLoader().getResource(resource);
        if (url == null) {
            url = Docx4jPdfConverter.class.getClassLoader().getResource(resource);
        }
        if (url == null) {
            throw new IOException("classpath 中找不到字体资源: " + resource);
        }
        String suffix = resource.substring(resource.lastIndexOf('.'));
        Path tmp = Files.createTempFile("wordpdf-font-", suffix);
        try (InputStream in = url.openStream()) {
            Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
        }
        tmp.toFile().deleteOnExit();
        return setFontFile(docFontName, tmp);
    }

    @Override
    public void convert(Path docxPath, Path pdfPath) throws IOException {
        if (!Files.isRegularFile(docxPath)) {
            throw new IOException("输入文件不存在: " + docxPath);
        }
        Path parent = pdfPath.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (InputStream in = Files.newInputStream(docxPath);
             OutputStream out = Files.newOutputStream(pdfPath)) {
            convertInternal(in, out);
        } catch (Docx4JException e) {
            throw new IOException("docx4j 转换 PDF 失败: " + e.getMessage(), e);
        }
    }

        /** 流式转换入口，供内部流模式复用。 */
    void convert(InputStream docxIn, OutputStream pdfOut) throws IOException {
        try {
            convertInternal(docxIn, pdfOut);
        } catch (Docx4JException e) {
            throw new IOException("docx4j 转换 PDF 失败: " + e.getMessage(), e);
        }
    }

    private void convertInternal(InputStream in, OutputStream out) throws Docx4JException {
        long t0 = System.nanoTime();
        WordprocessingMLPackage wordMLPackage = WordprocessingMLPackage.load(in);
        profile("docx4j load", t0);


        if (autoMapChineseFonts || !bundledFontFiles.isEmpty() || !extraMappings.isEmpty()) {
            t0 = System.nanoTime();
            Mapper mapper = buildFontMapper();
            profile("font mapper", t0);
            wordMLPackage.setFontMapper(mapper);
        }

        t0 = System.nanoTime();
        int exportFlag = xslCompatibleMode
                ? Docx4J.FLAG_EXPORT_PREFER_XSL
                : Docx4J.FLAG_EXPORT_PREFER_NONXSL;
        Docx4J.toPDF(wordMLPackage, out, exportFlag);
        profile("toPDF", t0);
    }

    private static void profile(String name, long start) {
        if (Boolean.getBoolean("wordpdf.profile")) {
            System.err.printf("[PROFILE] %-14s %.3fs%n", name, (System.nanoTime() - start) / 1e9);
        }
    }

        /** 扫描系统字体并建立映射表。 */
    private Mapper buildFontMapper() throws Docx4JException {
        if (FONTS_DISCOVERED.compareAndSet(false, true)) {
            try {
                PhysicalFonts.discoverPhysicalFonts();
            } catch (Exception e) {

                FONTS_DISCOVERED.set(false);
            }
        }


        for (Map.Entry<String, Path> entry : bundledFontFiles.entrySet()) {
            PhysicalFonts.addPhysicalFonts(entry.getKey(), entry.getValue().toUri());
        }

        Mapper mapper = new IdentityPlusMapper();


        for (Map.Entry<String, Path> entry : bundledFontFiles.entrySet()) {
            PhysicalFont font = PhysicalFonts.get(entry.getKey());
            if (font != null) {
                mapper.put(entry.getKey(), font);
            }
        }


        for (Map.Entry<String, String[]> entry : CN_FONT_ALIASES.entrySet()) {
            PhysicalFont font = firstAvailable(entry.getValue());
            if (font != null) {
                mapper.put(entry.getKey(), font);
            }
        }

        for (Map.Entry<String, String> entry : extraMappings.entrySet()) {
            PhysicalFont font = PhysicalFonts.get(entry.getValue());
            if (font == null) {
                font = firstAvailable(new String[]{entry.getValue()});
            }
            if (font != null) {
                mapper.put(entry.getKey(), font);
            }
        }
        return mapper;
    }

        /** 从候选字体名里取第一个系统里存在的。 */
    private static PhysicalFont firstAvailable(String[] names) {
        for (String name : names) {
            PhysicalFont font = PhysicalFonts.get(name);
            if (font != null) {
                return font;
            }
        }
        return null;
    }

    private static Map<String, String[]> buildCnAliases() {
        Map<String, String[]> map = new LinkedHashMap<>();
        map.put("宋体", new String[]{"SimSun", "宋体", "SimSun-ExtB", "Noto Serif CJK SC", "Source Han Serif SC"});
        map.put("宋体(正文)", new String[]{"SimSun", "宋体"});
        map.put("宋体(标题)", new String[]{"SimSun", "宋体"});
        map.put("新宋体", new String[]{"NSimSun", "宋体", "SimSun"});
        map.put("仿宋", new String[]{"FangSong", "仿宋", "FangSong_GB2312"});
        map.put("仿宋_GB2312", new String[]{"FangSong_GB2312", "FangSong", "仿宋"});
        map.put("楷体", new String[]{"KaiTi", "楷体", "KaiTi_GB2312"});
        map.put("楷体_GB2312", new String[]{"KaiTi_GB2312", "KaiTi", "楷体"});
        map.put("黑体", new String[]{"SimHei", "黑体", "Noto Sans CJK SC", "Source Han Sans SC"});
        map.put("微软雅黑", new String[]{"Microsoft YaHei", "微软雅黑", "msyh", "Noto Sans CJK SC"});
        map.put("微软雅黑 Light", new String[]{"Microsoft YaHei Light", "微软雅黑", "Microsoft YaHei"});
        map.put("等线", new String[]{"DengXian", "等线", "Microsoft YaHei"});
        map.put("华文宋体", new String[]{"STSong", "宋体", "SimSun"});
        map.put("华文黑体", new String[]{"STHeiti", "黑体", "SimHei"});
        map.put("华文楷体", new String[]{"STKaiti", "楷体", "KaiTi"});
        map.put("华文仿宋", new String[]{"STFangsong", "仿宋", "FangSong"});
        map.put("细明体", new String[]{"MingLiU", "PMingLiU", "SimSun"});
        map.put("新细明体", new String[]{"PMingLiU", "MingLiU", "SimSun"});
        map.put("Arial Unicode MS", new String[]{"Arial Unicode MS", "Microsoft YaHei", "Noto Sans CJK SC"});
        return map;
    }
}
