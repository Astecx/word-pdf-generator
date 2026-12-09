/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf;

import org.astec.wordpdf.converter.Docx4jPdfConverter;
import org.astec.wordpdf.converter.PdfConverter;
import org.astec.wordpdf.data.JsonData;
import org.astec.wordpdf.pdf.PdfMerger;
import org.astec.wordpdf.sign.PdfDigitalSignature;
import org.astec.wordpdf.stamp.PdfSeal;
import org.astec.wordpdf.stamp.PdfStamper;
import org.astec.wordpdf.stamp.PdfWatermark;
import org.astec.wordpdf.template.PlaceholderReplacer;
import org.astec.wordpdf.template.TableRowExpander;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.xmlbeans.XmlCursor;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTP;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Word 模板 -> PDF 一站式生成器。
 */
public class WordToPdfGenerator {

    private static final Logger log = LoggerFactory.getLogger(WordToPdfGenerator.class);

    private final PdfConverter pdfConverter;

    /**
     * 使用默认的纯 Java 转换器（docx4j + Apache FOP），无需安装任何外部软件。
     */
    public WordToPdfGenerator() {
        this(new Docx4jPdfConverter());
    }

    /**
     * 预热默认转换器。
     */
    public static void warmUp() throws IOException {
        Docx4jPdfConverter.warmUp();
    }

        /** 用常用模板预热，连模板涉及的字体、图片和复杂表格一起提前初始化。 */
    public static void warmUp(Path templateDocx) throws IOException {
        Docx4jPdfConverter.warmUp(templateDocx);
    }

        /** 可注入自定义转换器（例如 LibreOffice、Aspose 等）。 */
    public WordToPdfGenerator(PdfConverter pdfConverter) {
        if (pdfConverter == null) {
            throw new IllegalArgumentException("pdfConverter 不能为 null");
        }
        this.pdfConverter = pdfConverter;
    }

        /** 返回当前使用的 PDF 转换器。 */
    public PdfConverter getPdfConverter() {
        return pdfConverter;
    }

    /**
     * JSON 字符串 -> 数据 Map 的解析器。
     */
    @FunctionalInterface
    public interface JsonParser {
                /** 把 JSON 文本解析成 Map；格式错误应抛 RuntimeException（如 IllegalArgumentException）。 */
        Map<String, Object> parse(String json);
    }

        /** 当前 JSON 解析器，默认内置实现。 */
    private JsonParser jsonParser = JsonData::parse;

    /**
     * 替换 JSON 解析器（例如改用 Jackson / fastjson 解析，以便支持注释等宽松语法）。
     *
     * @param parser 解析器，不能为 null
     */
    public WordToPdfGenerator setJsonParser(JsonParser parser) {
        if (parser == null) {
            throw new IllegalArgumentException("jsonParser 不能为 null");
        }
        this.jsonParser = parser;
        return this;
    }

        /** 是否在转换前清理文档末尾的连续空段落，默认开启（避免多出一张空白页）。 */
    private boolean trimEmptyTail = true;

        /** 生成后自动叠加的水印，null 表示不加。 */
    private PdfWatermark watermark;

        /** 生成后自动加盖的印章（按添加顺序叠加，后加的在上层）。 */
    private final List<PdfSeal> seals = new ArrayList<>();

        /** 生成后对最终 PDF 施加的数字签名，null 表示不签。 */
    private PdfDigitalSignature digitalSignature;

    /**
     * 设置数字签名（PKI 签名，不是图片章）。
     *
     * @see PdfDigitalSignature
     */
    public WordToPdfGenerator setDigitalSignature(PdfDigitalSignature signature) {
        this.digitalSignature = signature;
        return this;
    }

        /** 取消数字签名（复用同一个 generator 实例时用）。 */
    public WordToPdfGenerator clearDigitalSignature() {
        this.digitalSignature = null;
        return this;
    }

        /** 是否配置了数字签名。 */
    public boolean hasDigitalSignature() {
        return digitalSignature != null;
    }

    /**
     * 设置水印（文字或图片），生成 PDF 后自动叠加到每一页。
     */
    public WordToPdfGenerator setWatermark(PdfWatermark watermark) {
        this.watermark = watermark;
        return this;
    }

    /**
     * 追加一个电子印章（图片章）。
     */
    public WordToPdfGenerator addSeal(PdfSeal seal) {
        if (seal != null) {
            this.seals.add(seal);
        }
        return this;
    }

        /** 清空所有水印与印章（复用同一个 generator 实例时用）。 */
    public WordToPdfGenerator clearStamps() {
        this.watermark = null;
        this.seals.clear();
        return this;
    }

        /** 是否配置了水印或印章。 */
    public boolean hasStamps() {
        return watermark != null || !seals.isEmpty();
    }

    /**
     * 是否在转换前删除文档末尾的**连续空段落**。
     *
     * @param enable false 表示保持模板原样（例如空段落是有意留白）
     */
    public WordToPdfGenerator setTrimTrailingEmptyParagraphs(boolean enable) {
        this.trimEmptyTail = enable;
        return this;
    }

    /**
     * 清理文档末尾的连续空段落，返回删除的段落数。
     */
    public static int trimTrailingEmptyParagraphs(XWPFDocument doc) {
        int removed = 0;
        while (true) {
            List<IBodyElement> body = doc.getBodyElements();
            if (body.isEmpty()) {
                break;
            }
            IBodyElement last = body.get(body.size() - 1);
            if (!(last instanceof XWPFParagraph)) {
                break;
            }
            XWPFParagraph p = (XWPFParagraph) last;
            if (!isRemovableEmptyParagraph(p)) {
                break;
            }
            doc.removeBodyElement(body.size() - 1);
            removed++;
        }

        List<IBodyElement> body = doc.getBodyElements();
        if (!body.isEmpty() && !(body.get(body.size() - 1) instanceof XWPFParagraph)) {
            doc.createParagraph();
        }
        return removed;
    }

        /** 判断段落是否为空且可以安全删除。 */
    private static boolean isRemovableEmptyParagraph(XWPFParagraph p) {
        if (!p.getText().trim().isEmpty()) {
            return false;
        }
        CTP ctp = p.getCTP();
        if (ctp == null) {
            return false;
        }


        XmlCursor cur = ctp.newCursor();
        try {
            int depth = 0;
            while (cur.hasNextToken()) {
                if (cur.isStart()) {
                    depth++;
                    String name = cur.getName() == null ? null : cur.getName().getLocalPart();
                    if ("drawing".equals(name) || "pict".equals(name)
                            || "object".equals(name) || "sectPr".equals(name)) {
                        return false;
                    }
                } else if (cur.isEnd()) {
                    depth--;
                    if (depth == 0) {
                        break;
                    }
                }
                cur.toNextToken();
            }
        } finally {
            cur.close();
        }
        return true;
    }

    /**
     * 从模板文件生成 PDF 文件。
     *
     * @param templatePath Word 模板（.docx）
     * @param outputPdf    输出 PDF 路径
     * @param data         占位符数据
     */
    public void generate(Path templatePath, Path outputPdf, Map<String, Object> data) throws IOException {
        if (!Files.isRegularFile(templatePath)) {
            throw new IOException("模板文件不存在: " + templatePath);
        }
        ensureSuffix(outputPdf, ".pdf", "generate", "PDF");
        Path parent = outputPdf.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (InputStream in = Files.newInputStream(templatePath);
             OutputStream out = Files.newOutputStream(outputPdf)) {
            generate(in, out, data);
        }
    }

    /**
     * 从模板文件生成 PDF 文件，数据用 <b>JSON 字符串</b>提供。
     *
     * @throws IllegalArgumentException JSON 格式错误（信息含行列号，便于定位）
     * @see JsonData#parse(String)
     */
    public void generate(Path templatePath, Path outputPdf, String json) throws IOException {
        generate(templatePath, outputPdf, jsonParser.parse(json));
    }

    /**
     * 从模板文件生成 PDF 文件，数据可以是 Map、JSON 字符串，或任何 {@code toString()} 返回 JSON 对象的类型（Jackson {@code ObjectNode}、 {@code org.
     */
    public void generate(Path templatePath, Path outputPdf, Object jsonOrMap) throws IOException {
        generate(templatePath, outputPdf, JsonData.of(jsonOrMap));
    }

    /**
     * 从输入流生成 PDF 到输出流（适合 Web 服务场景）。
     */
    public void generate(InputStream templateIn, OutputStream pdfOut, Map<String, Object> data)
            throws IOException {
        Path tmpDocx = null;
        Path tmpPdf = null;
        try {
            tmpDocx = Files.createTempFile("word-template-", ".docx");
            tmpPdf = Files.createTempFile("word-result-", ".pdf");

            long t0 = System.nanoTime();
            try (XWPFDocument doc = new XWPFDocument(templateIn)) {

                if (trimEmptyTail) {
                    int removed = trimTrailingEmptyParagraphs(doc);
                    if (removed > 0) {
                        log.debug("已清理文档末尾 {} 个空段落（避免多出空白页）", removed);
                    }
                }

                Map<String, Object> fill = withSealSentinels(data);
                checkData(doc, fill);

                TableRowExpander.expand(doc, fill);

                appendSealSentinels(doc);
                PlaceholderReplacer.replace(doc, fill);
                try (OutputStream docOut = Files.newOutputStream(tmpDocx)) {
                    doc.write(docOut);
                }
            }
            profile("fill+docx", t0);


            t0 = System.nanoTime();
            pdfConverter.convert(tmpDocx, tmpPdf);
            profile("convert total", t0);


            Path finalPdf = tmpPdf;
            Path stamped = null;
            t0 = System.nanoTime();
            if (hasStamps()) {
                stamped = Files.createTempFile("word-stamped-", ".pdf");
                try (PDDocument doc = Loader.loadPDF(tmpPdf.toFile())) {
                    PdfStamper.apply(doc, watermark, seals);
                    doc.save(stamped.toFile());
                }
                finalPdf = stamped;
            }
            profile("stamp", t0);
            try {

                if (digitalSignature != null) {
                    digitalSignature.sign(finalPdf, pdfOut);
                } else {
                    Files.copy(finalPdf, pdfOut);
                }
            } finally {
                if (stamped != null) {
                    deleteQuietly(stamped);
                }
            }
        } finally {
            deleteQuietly(tmpDocx);
            deleteQuietly(tmpPdf);
        }
    }

        /** 从输入流生成 PDF，数据用 JSON 字符串提供（Web 场景上传模板后直接套 JSON）。 */
    public void generate(InputStream templateIn, OutputStream pdfOut, String json) throws IOException {
        generate(templateIn, pdfOut, jsonParser.parse(json));
    }

        /** 从输入流生成 PDF，数据可以是 Map、JSON 字符串或 JSON 对象。 */
    public void generate(InputStream templateIn, OutputStream pdfOut, Object jsonOrMap) throws IOException {
        generate(templateIn, pdfOut, JsonData.of(jsonOrMap));
    }

    /**
     * 只生成填充后的 DOCX，不转 PDF。
     */
    public void generateDocx(Path templatePath, Path outputDocx, Map<String, Object> data)
            throws IOException {
        if (digitalSignature != null) {
            log.warn("generateDocx 只产出 Word 文件，数字签名不会生效（签名只作用于 PDF）");
        }
        ensureSuffix(outputDocx, ".docx", "generateDocx", "Word(.docx)");
        Path parent = outputDocx.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (InputStream in = Files.newInputStream(templatePath);
             XWPFDocument doc = new XWPFDocument(in);
             OutputStream out = Files.newOutputStream(outputDocx)) {
            if (trimEmptyTail) {
                trimTrailingEmptyParagraphs(doc);
            }
            checkData(doc, data);
            TableRowExpander.expand(doc, data);
            PlaceholderReplacer.replace(doc, data);
            doc.write(out);
        }
    }

        /** 只生成填充后的 DOCX，数据用 JSON 字符串提供。 */
    public void generateDocx(Path templatePath, Path outputDocx, String json) throws IOException {
        generateDocx(templatePath, outputDocx, jsonParser.parse(json));
    }

        /** 只生成填充后的 DOCX，数据可以是 Map、JSON 字符串或 JSON 对象。 */
    public void generateDocx(Path templatePath, Path outputDocx, Object jsonOrMap) throws IOException {
        generateDocx(templatePath, outputDocx, JsonData.of(jsonOrMap));
    }

    /**
     * 填充前自检：把两类容易"看起来没填进去"的问题打成告警日志。
     */
    private void checkData(XWPFDocument doc, Map<String, Object> data) {
        if (data == null) {
            return;
        }
        List<String> missing = PlaceholderReplacer.findUnresolved(doc, data);
        if (!missing.isEmpty()) {
            log.warn("模板中有 {} 个占位符在数据里找不到对应值，将被替换为空: {}",
                    missing.size(), missing);
        }

        Set<String> roots = new TreeSet<>();
        for (String root : PlaceholderReplacer.findRootKeys(doc)) {
            roots.add(root.toLowerCase());
        }
        List<String> unused = new ArrayList<>();
        for (String key : data.keySet()) {
            if (key != null && !roots.contains(key.toLowerCase())) {
                unused.add(key);
            }
        }
        if (!unused.isEmpty()) {
            Collections.sort(unused);
            log.warn("数据中有 {} 个 key 未被模板使用（请检查字段名/大小写）: {}",
                    unused.size(), unused);
        }
    }

    /**
     * 处理「按占位符锚定」的印章在数据侧的约定。
     *
     * @return 处理后的数据副本；没有占位符锚定时原样返回
     */
    private Map<String, Object> withSealSentinels(Map<String, Object> data) {
        Map<String, Object> copy = null;
        for (PdfSeal seal : seals) {
            String key = seal.getPlaceholderKey();
            if (key == null) {
                continue;
            }
            if (copy == null) {
                copy = new HashMap<>(data == null ? Collections.<String, Object>emptyMap() : data);
            }

            if (PlaceholderReplacer.resolve(key, data) == null) {
                copy.put(key, "");
            }
        }
        return copy == null ? data : copy;
    }

    /**
     * 在含有 {@code ${key}} 的段落里、紧贴占位符原位注入一枚<b>看不见的定位标记</b>（1pt 白字）。
     */
    private void appendSealSentinels(XWPFDocument doc) {
        for (PdfSeal seal : seals) {
            String key = seal.getPlaceholderKey();
            if (key == null) {
                continue;
            }
            String sentinel = PdfSeal.sentinelOf(key);
            String endSentinel = PdfSeal.endSentinelOf(key);
            String token = "${" + key + "}";
            int marked = 0;
            for (XWPFParagraph p : allParagraphs(doc)) {
                if (!containsIgnoreCase(PlaceholderReplacer.keysIn(p.getText()), key)) {
                    continue;
                }

                PlaceholderReplacer.mergeRuns(p);
                List<XWPFRun> runs = p.getRuns();
                if (runs == null || runs.isEmpty()) {
                    continue;
                }
                String text = runs.get(0).getText(0);
                if (text == null) {
                    continue;
                }
                String lower = text.toLowerCase();
                String lowerToken = token.toLowerCase();


                List<String[]> segments = new ArrayList<>();
                int cursor = 0;
                while (true) {
                    int idx = lower.indexOf(lowerToken, cursor);
                    if (idx < 0) {
                        break;
                    }
                    int end = idx + token.length();
                    if (idx > cursor) {
                        segments.add(new String[]{text.substring(cursor, idx), "text"});
                    }
                    segments.add(new String[]{sentinel, "marker"});
                    segments.add(new String[]{text.substring(idx, end), "text"});
                    segments.add(new String[]{endSentinel, "marker"});
                    cursor = end;
                }
                if (segments.isEmpty()) {
                    continue;
                }
                if (cursor < text.length()) {
                    segments.add(new String[]{text.substring(cursor), "text"});
                }


                for (int r = runs.size() - 1; r >= 1; r--) {
                    p.removeRun(r);
                }
                CTRPr baseRPr = runs.get(0).getCTR().getRPr();
                runs.get(0).setText(segments.get(0)[0], 0);
                for (int s = 1; s < segments.size(); s++) {
                    String[] seg = segments.get(s);
                    XWPFRun run = p.insertNewRun(s);

                    if (baseRPr != null) {
                        run.getCTR().setRPr((CTRPr) baseRPr.copy());
                    }
                    run.setText(seg[0], 0);
                    if ("marker".equals(seg[1])) {
                        run.setFontSize(1);
                        run.setColor("FFFFFF");
                    }
                }
                marked++;
            }
            if (marked == 0) {
                log.warn("模板里没有占位符 ${{{}}}，印章无处可盖：请在模板的盖章位置写上它，"
                        + "或改用 anchorByText/anchorAt 定位", key);
            }
        }
    }

    private static void profile(String name, long start) {
        if (Boolean.getBoolean("wordpdf.profile")) {
            System.err.printf("[PROFILE] %-14s %.3fs%n", name, (System.nanoTime() - start) / 1e9);
        }
    }

        /** 文档里所有段落：正文 + 表格（含嵌套）+ 页眉 + 页脚。 */
    private static List<XWPFParagraph> allParagraphs(XWPFDocument doc) {
        List<XWPFParagraph> list = new ArrayList<>(doc.getParagraphs());
        for (XWPFTable table : doc.getTables()) {
            collectTableParagraphs(table, list);
        }
        for (XWPFHeaderFooter hf : doc.getHeaderList()) {
            list.addAll(hf.getParagraphs());
            for (XWPFTable t : hf.getTables()) {
                collectTableParagraphs(t, list);
            }
        }
        for (XWPFHeaderFooter hf : doc.getFooterList()) {
            list.addAll(hf.getParagraphs());
            for (XWPFTable t : hf.getTables()) {
                collectTableParagraphs(t, list);
            }
        }
        return list;
    }

    private static void collectTableParagraphs(XWPFTable table,
                                               List<XWPFParagraph> out) {
        for (XWPFTableRow row : table.getRows()) {
            for (XWPFTableCell cell : row.getTableCells()) {
                out.addAll(cell.getParagraphs());
                for (XWPFTable nested : cell.getTables()) {
                    collectTableParagraphs(nested, out);
                }
            }
        }
    }

    private static boolean containsIgnoreCase(List<String> list, String key) {
        for (String s : list) {
            if (s != null && s.equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 同一个模板 + 多份数据：逐份生成 PDF，最后按顺序合并成一个 PDF。
     *
     * @param template  共用的 Word 模板
     * @param dataList  每份提单的数据，列表顺序即 PDF 页序
     * @param outputPdf 合并后的 PDF
     */
    public void generateAndMerge(Path template, List<Map<String, Object>> dataList, Path outputPdf)
            throws IOException {
        if (dataList == null || dataList.isEmpty()) {
            throw new IllegalArgumentException("数据列表不能为空");
        }
        List<Path> templates = new ArrayList<>();
        for (int i = 0; i < dataList.size(); i++) {
            templates.add(template);
        }
        generateAndMerge(templates, dataList, outputPdf);
    }

    /**
     * 多个模板 + 各自的数据：逐份生成 PDF，最后按顺序合并成一个 PDF。
     *
     * @param templates 模板列表（顺序即合并顺序）
     * @param dataList  与模板一一对应的数据
     * @param outputPdf 合并后的 PDF
     */
    public void generateAndMerge(List<Path> templates, List<Map<String, Object>> dataList,
                                 Path outputPdf) throws IOException {
        if (templates == null || dataList == null) {
            throw new IllegalArgumentException("模板列表和数据列表都不能为 null");
        }
        if (templates.size() != dataList.size()) {
            throw new IllegalArgumentException(
                    "模板数量(" + templates.size() + ")与数据数量(" + dataList.size() + ")不一致");
        }
        if (templates.isEmpty()) {
            throw new IllegalArgumentException("模板列表不能为空");
        }

        List<Path> pdfs = new ArrayList<>();


        PdfDigitalSignature signature = this.digitalSignature;
        this.digitalSignature = null;
        try {
            for (int i = 0; i < templates.size(); i++) {
                Path tmpPdf = Files.createTempFile("word-merge-", ".pdf");
                pdfs.add(tmpPdf);
                generate(templates.get(i), tmpPdf, dataList.get(i));
            }
            PdfMerger.merge(pdfs, outputPdf);
        } finally {
            this.digitalSignature = signature;
            for (Path pdf : pdfs) {
                deleteQuietly(pdf);
            }
        }
        if (signature != null) {
            signature.sign(outputPdf, outputPdf);
        }
    }

    /**
     * 同一模板 + 多份 JSON 数据：逐份生成 PDF 后按顺序合并成一个。
     *
     * @param template  共用的 Word 模板
     * @param jsonList  每份数据一个 JSON 字符串，列表顺序即 PDF 页序
     * @param outputPdf 合并后的 PDF
     */
    public void generateAndMergeJson(Path template, List<String> jsonList, Path outputPdf)
            throws IOException {
        generateAndMerge(template, parseAll(jsonList), outputPdf);
    }

    /**
     * 多个模板 + 各自的 JSON 数据：逐份生成 PDF 后按顺序合并成一个。
     *
     * @param templates 模板列表（顺序即合并顺序）
     * @param jsonList  与模板一一对应的 JSON 字符串
     * @param outputPdf 合并后的 PDF
     */
    public void generateAndMergeJson(List<Path> templates, List<String> jsonList, Path outputPdf)
            throws IOException {
        generateAndMerge(templates, parseAll(jsonList), outputPdf);
    }

        /** 批量把 JSON 字符串解析成 Map 列表。 */
    private List<Map<String, Object>> parseAll(List<String> jsonList) {
        if (jsonList == null || jsonList.isEmpty()) {
            throw new IllegalArgumentException("JSON 数据列表不能为空");
        }
        List<Map<String, Object>> dataList = new ArrayList<>(jsonList.size());
        for (int i = 0; i < jsonList.size(); i++) {
            String json = jsonList.get(i);
            if (json == null) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 份 JSON 数据为 null");
            }
            try {
                dataList.add(jsonParser.parse(json));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 份 JSON 解析失败: "
                        + e.getMessage(), e);
            }
        }
        return dataList;
    }

    /**
     * 检查输出文件扩展名是否与产出格式匹配。
     */
    private static void ensureSuffix(Path output, String expectedExt, String method, String produces) {
        if (output == null) {
            throw new IllegalArgumentException("输出路径不能为 null");
        }
        String name = output.getFileName() == null
                ? "" : output.getFileName().toString().toLowerCase();
        String wrongExt = ".pdf".equals(expectedExt) ? ".docx" : ".pdf";
        if (name.endsWith(wrongExt)) {
            String hint = ".pdf".equals(expectedExt)
                    ? "只想产出 Word 请改用 generateDocx()"
                    : "要产出 PDF 请改用 generate()";
            throw new IllegalArgumentException(method + "() 产出的是 " + produces
                    + "，但输出路径是 " + output.getFileName() + "。" + hint
                    + "，或者把扩展名改成 " + expectedExt + "。");
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {        }
    }
}
