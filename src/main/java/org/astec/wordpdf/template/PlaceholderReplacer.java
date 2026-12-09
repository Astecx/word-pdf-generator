/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.template;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.xmlbeans.impl.xb.xmlschema.SpaceAttribute;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTR;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTText;

import java.math.BigDecimal;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 在 Word(.
 */
public final class PlaceholderReplacer {

        /** 匹配 ${...} */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)\\}");

        /** 匹配 list[3].field */
    private static final Pattern INDEXED = Pattern.compile("^([A-Za-z_]\\w*)\\[(\\d+)\\]\\.(.*)$");

        /** 默认开启「忽略大小写」回退匹配 */
    public static final boolean DEFAULT_IGNORE_CASE = true;

    private PlaceholderReplacer() {}


        /** 替换整个文档（正文 + 页眉 + 页脚）中的占位符，默认忽略大小写回退。 */
    public static void replace(XWPFDocument doc, Map<String, Object> data) {
        replace(doc, data, DEFAULT_IGNORE_CASE);
    }

    /**
     * 替换整个文档中的占位符。
     *
     * @param ignoreCase 精确匹配失败后是否允许忽略大小写回退匹配
     */
    public static void replace(XWPFDocument doc, Map<String, Object> data, boolean ignoreCase) {
        for (XWPFParagraph p : doc.getParagraphs()) {
            replaceInParagraph(p, data, ignoreCase);
        }
        for (XWPFTable table : doc.getTables()) {
            replaceInTable(table, data, ignoreCase);
        }
        for (XWPFHeader header : doc.getHeaderList()) {
            replaceInHeaderFooter(header, data, ignoreCase);
        }
        for (XWPFHeaderFooter footer : doc.getFooterList()) {
            replaceInHeaderFooter(footer, data, ignoreCase);
        }
    }

        /** 替换单个表格（递归处理嵌套表格）中的占位符。 */
    public static void replaceInTable(XWPFTable table, Map<String, Object> data) {
        replaceInTable(table, data, DEFAULT_IGNORE_CASE);
    }

    public static void replaceInTable(XWPFTable table, Map<String, Object> data, boolean ignoreCase) {
        for (XWPFTableRow row : table.getRows()) {
            replaceInRow(row, data, ignoreCase);
        }
    }

        /** 替换单行（含嵌套表格）中的占位符。 */
    public static void replaceInRow(XWPFTableRow row, Map<String, Object> data) {
        replaceInRow(row, data, DEFAULT_IGNORE_CASE);
    }

    public static void replaceInRow(XWPFTableRow row, Map<String, Object> data, boolean ignoreCase) {
        for (XWPFTableCell cell : row.getTableCells()) {
            for (XWPFParagraph p : cell.getParagraphs()) {
                replaceInParagraph(p, data, ignoreCase);
            }
            for (XWPFTable nested : cell.getTables()) {
                replaceInTable(nested, data, ignoreCase);
            }
        }
    }

        /** 替换单个段落中的占位符。 */
    public static void replaceInParagraph(XWPFParagraph paragraph, Map<String, Object> data) {
        replaceInParagraph(paragraph, data, DEFAULT_IGNORE_CASE);
    }

    public static void replaceInParagraph(XWPFParagraph paragraph, Map<String, Object> data,
                                          boolean ignoreCase) {
        List<XWPFRun> runs = paragraph.getRuns();
        if (runs == null || runs.isEmpty()) {
            return;
        }


        for (XWPFRun run : runs) {
            String text = run.getText(0);
            if (text == null || text.isEmpty()) {
                continue;
            }
            String replaced = doReplace(text, data, ignoreCase);
            if (!replaced.equals(text)) {
                applyText(run, replaced);
            }
        }


        StringBuilder sb = new StringBuilder();
        for (XWPFRun run : runs) {
            String t = run.getText(0);
            if (t != null) {
                sb.append(t);
            }
        }
        if (!PLACEHOLDER.matcher(sb.toString()).find()) {
            return;
        }


        String merged = doReplace(sb.toString(), data, ignoreCase);
        applyText(runs.get(0), merged);
        for (int i = 1; i < runs.size(); i++) {
            runs.get(i).setText("", 0);
        }
    }

        /** 把一个段落里所有 Run 的文字合并到第一个 Run，便于后续正则处理。 */
    public static void mergeRuns(XWPFParagraph paragraph) {
        List<XWPFRun> runs = paragraph.getRuns();
        if (runs == null || runs.size() <= 1) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (XWPFRun run : runs) {
            String t = run.getText(0);
            if (t != null) {
                sb.append(t);
            }
        }
        runs.get(0).setText(sb.toString(), 0);
        for (int i = 1; i < runs.size(); i++) {
            runs.get(i).setText("", 0);
        }
    }


    /**
     * 列出文档中出现的所有占位符 key（正文、表格、嵌套表格、页眉、页脚），去重且保持出现顺序。
     */
    public static List<String> findPlaceholders(XWPFDocument doc) {
        Set<String> keys = new LinkedHashSet<>();
        for (XWPFParagraph p : doc.getParagraphs()) {
            keys.addAll(keysIn(p.getText()));
        }
        for (XWPFTable table : doc.getTables()) {
            collectKeysFromTable(table, keys);
        }
        for (XWPFHeaderFooter hf : doc.getHeaderList()) {
            for (XWPFParagraph p : hf.getParagraphs()) {
                keys.addAll(keysIn(p.getText()));
            }
            for (XWPFTable table : hf.getTables()) {
                collectKeysFromTable(table, keys);
            }
        }
        for (XWPFHeaderFooter hf : doc.getFooterList()) {
            for (XWPFParagraph p : hf.getParagraphs()) {
                keys.addAll(keysIn(p.getText()));
            }
            for (XWPFTable table : hf.getTables()) {
                collectKeysFromTable(table, keys);
            }
        }
        return new ArrayList<>(keys);
    }

    private static void collectKeysFromTable(XWPFTable table, Set<String> keys) {
        for (XWPFTableRow row : table.getRows()) {
            for (XWPFTableCell cell : row.getTableCells()) {
                for (XWPFParagraph p : cell.getParagraphs()) {
                    keys.addAll(keysIn(p.getText()));
                }
                for (XWPFTable nested : cell.getTables()) {
                    collectKeysFromTable(nested, keys);
                }
            }
        }
    }

    /**
     * 返回「模板里有、但 data 中取不到值」的占位符列表（默认按忽略大小写规则判断）。
     */
    public static List<String> findUnresolved(XWPFDocument doc, Map<String, Object> data) {
        return findUnresolved(doc, data, DEFAULT_IGNORE_CASE);
    }

    public static List<String> findUnresolved(XWPFDocument doc, Map<String, Object> data,
                                              boolean ignoreCase) {
        List<String> missing = new ArrayList<>();
        for (String key : findPlaceholders(doc)) {


            String root = key.split("[\\[.]", 2)[0].trim();
            if (lookup(data, root, ignoreCase) instanceof List) {
                continue;
            }
            if (resolve(key, data, ignoreCase) == null) {
                missing.add(key);
            }
        }
        return missing;
    }

        /** 返回模板中所有占位符的「根 key」（第一个 . 或 [ 之前的部分）。 */
    public static Set<String> findRootKeys(XWPFDocument doc) {
        Set<String> roots = new LinkedHashSet<>();
        for (String key : findPlaceholders(doc)) {
            roots.add(key.split("[\\[.]", 2)[0].trim());
        }
        return roots;
    }


    private static void replaceInHeaderFooter(XWPFHeaderFooter hf, Map<String, Object> data,
                                              boolean ignoreCase) {
        for (XWPFParagraph p : hf.getParagraphs()) {
            replaceInParagraph(p, data, ignoreCase);
        }
        for (XWPFTable table : hf.getTables()) {
            replaceInTable(table, data, ignoreCase);
        }
    }

    /**
     * 把文本写入 Run，并把其中的换行符转换成 Word 的 {@code <w:br/>}。
     */
    private static void applyText(XWPFRun run, String value) {
        String text = value.replace("\r\n", "\n").replace('\r', '\n');
        CTR ctr = run.getCTR();

        while (ctr.sizeOfTArray() > 0) {
            ctr.removeT(0);
        }
        while (ctr.sizeOfBrArray() > 0) {
            ctr.removeBr(0);
        }
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                ctr.addNewBr();
            }
            CTText t = ctr.addNewT();
            t.setStringValue(lines[i]);
            t.setSpace(SpaceAttribute.Space.PRESERVE);
        }
    }

        /** 用正则把文本中所有 ${...} 替换为对应值。 */
    private static String doReplace(String text, Map<String, Object> data, boolean ignoreCase) {
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String key = m.group(1).trim();
            Object value = resolve(key, data, ignoreCase);
            String replacement = format(value);
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 解析 key，支持：
     */
    public static Object resolve(String key, Map<String, Object> data) {
        return resolve(key, data, DEFAULT_IGNORE_CASE);
    }

    public static Object resolve(String key, Map<String, Object> data, boolean ignoreCase) {
        if (key == null || key.isEmpty() || data == null) {
            return null;
        }


        Matcher indexed = INDEXED.matcher(key);
        if (indexed.matches()) {
            String listName = indexed.group(1);
            int index = Integer.parseInt(indexed.group(2));
            String rest = indexed.group(3);
            Object listObj = lookup(data, listName, ignoreCase);
            if (listObj instanceof List) {
                List<?> list = (List<?>) listObj;
                if (index < 0 || index >= list.size()) {
                    return null;
                }
                Object item = list.get(index);
                return rest.isEmpty() ? item : resolvePath(rest, item, ignoreCase);
            }
            return null;
        }


        int dot = key.indexOf('.');
        String first = dot < 0 ? key : key.substring(0, dot);
        Object root = lookup(data, first, ignoreCase);
        if (dot < 0) {
            return root;
        }
        return resolvePath(key.substring(dot + 1), root, ignoreCase);
    }

        /** 按 . 分割路径，逐层取 Map 值或 Java Bean 属性。 */
    private static Object resolvePath(String path, Object root, boolean ignoreCase) {
        Object current = root;
        for (String part : path.split("\\.")) {
            if (part.isEmpty()) {
                continue;
            }
            if (current == null) {
                return null;
            }
            if (current instanceof Map) {
                current = lookup((Map<String, Object>) current, part, ignoreCase);
            } else {
                current = readBeanProperty(current, part);
            }
        }
        return current;
    }

    /**
     * 精确优先的 key 查找；找不到时按 ignoreCase 做唯一的忽略大小写回退。
     */
    @SuppressWarnings("unchecked")
    private static Object lookup(Map<String, Object> data, String key, boolean ignoreCase) {
        if (data == null || key == null) {
            return null;
        }
        if (data.containsKey(key)) {
            return data.get(key);
        }
        if (!ignoreCase) {
            return null;
        }
        Object found = null;
        String matchedKey = null;
        for (Map.Entry<String, Object> e : data.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                if (matchedKey != null && !matchedKey.equals(e.getKey())) {
                    return null;
                }
                matchedKey = e.getKey();
                found = e.getValue();
            }
        }
        return found;
    }

        /** 通过 getter / isXxx 读取 Java Bean 属性。 */
    private static Object readBeanProperty(Object bean, String name) {
        String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        String[] candidates = {"get" + suffix, "is" + suffix, name};
        for (String methodName : candidates) {
            try {
                return bean.getClass().getMethod(methodName).invoke(bean);
            } catch (NoSuchMethodException ignored) {            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("读取属性失败: " + bean.getClass() + "." + name, e);
            }
        }
        return null;
    }

    /**
     * 把值转成展示字符串。
     */
    private static String format(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Date) {
            DateFormat df = new SimpleDateFormat("yyyy-MM-dd");
            return df.format((Date) value);
        }
        if (value instanceof BigDecimal) {
            return ((BigDecimal) value).toPlainString();
        }
        return String.valueOf(value);
    }

        /** 供 TableRowExpander 使用：取一行的完整文本。 */
    static String rowText(XWPFTableRow row) {
        StringBuilder sb = new StringBuilder();
        for (XWPFTableCell cell : row.getTableCells()) {
            for (XWPFParagraph p : cell.getParagraphs()) {
                sb.append(p.getText()).append('\n');
            }
        }
        return sb.toString();
    }

        /** 供 TableRowExpander 使用：合并一行内所有段落的 Run。 */
    static void mergeRunsInRow(XWPFTableRow row) {
        for (XWPFTableCell cell : row.getTableCells()) {
            for (XWPFParagraph p : cell.getParagraphs()) {
                mergeRuns(p);
            }
        }
    }

        /** 供 TableRowExpander 使用：取出一行中出现的所有普通 key。 */
    public static List<String> keysIn(String text) {
        List<String> keys = new ArrayList<>();
        Matcher m = PLACEHOLDER.matcher(text);
        while (m.find()) {
            keys.add(m.group(1).trim());
        }
        return keys;
    }
}
