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
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTrPr;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 根据 List 数据自动扩展 Word 表格行。
 */
public final class TableRowExpander {

        /**
     * 匹配 {@code ${listName.field}}，刻意不匹配 {@code ${listName[0].field}}，
     * 避免已经改写过的行被再次展开。
     */
    private static final Pattern LIST_FIELD =
            Pattern.compile("\\$\\{\\s*([A-Za-z_]\\w*)\\.([\\w.]+)\\s*\\}");

    private TableRowExpander() {}


        /** 展开整个文档（正文 + 页眉 + 页脚）中所有表格的列表行。 */
    public static void expand(XWPFDocument doc, Map<String, Object> data) {
        for (XWPFTable table : doc.getTables()) {
            expandInTable(table, data);
        }
        for (XWPFHeader header : doc.getHeaderList()) {
            for (XWPFTable t : header.getTables()) {
                expandInTable(t, data);
            }
        }
        for (XWPFHeaderFooter footer : doc.getFooterList()) {
            for (XWPFTable t : footer.getTables()) {
                expandInTable(t, data);
            }
        }
    }

    /**
     * 把指定行设置为「跨页时作为表头重复」。
     *
     * @param table    表格
     * @param rowIndex 行下标（0 开始）
     */
    public static void repeatHeaderRow(XWPFTable table, int rowIndex) {
        List<XWPFTableRow> rows = table.getRows();
        if (rowIndex < 0 || rowIndex >= rows.size()) {
            return;
        }
        CTTrPr trPr = rows.get(rowIndex).getCtRow().isSetTrPr()
                ? rows.get(rowIndex).getCtRow().getTrPr()
                : rows.get(rowIndex).getCtRow().addNewTrPr();
        if (trPr.sizeOfTblHeaderArray() == 0) {
            trPr.addNewTblHeader();
        }
    }


    private static void expandInTable(XWPFTable table, Map<String, Object> data) {
        boolean changed;
        do {
            changed = false;
            List<XWPFTableRow> rows = table.getRows();
            for (int i = 0; i < rows.size(); i++) {
                XWPFTableRow row = rows.get(i);


                for (XWPFTableCell cell : row.getTableCells()) {
                    for (XWPFTable nested : cell.getTables()) {
                        expandInTable(nested, data);
                    }
                }

                String text = PlaceholderReplacer.rowText(row);
                List<String> listNames = findListNames(text, data);
                if (listNames.isEmpty()) {
                    continue;
                }

                String listName = listNames.get(0);
                List<?> items = (List<?>) data.get(listName);


                PlaceholderReplacer.mergeRunsInRow(row);

                int pos = i;
                CTRow template = (CTRow) row.getCtRow().copy();


                for (int j = 0; j < items.size(); j++) {
                    CTRow copy = (CTRow) template.copy();
                    XWPFTableRow clone = new XWPFTableRow(copy, table);
                    PlaceholderReplacer.mergeRunsInRow(clone);
                    indexPlaceholders(clone, listName, j);
                    PlaceholderReplacer.replaceInRow(clone, data);
                    table.addRow(clone, pos + j);
                }


                table.removeRow(pos + items.size());

                changed = true;
                break;
            }
        } while (changed);
    }

        /** 找出这一行里需要展开的 List 名称。 */
    private static List<String> findListNames(String text, Map<String, Object> data) {
        List<String> names = new ArrayList<>();
        Matcher m = LIST_FIELD.matcher(text);
        while (m.find()) {
            String name = m.group(1);
            Object value = data.get(name);
            if (value instanceof List && !names.contains(name)) {
                names.add(name);
            }
        }
        return names;
    }

        /** 把拷贝行里的 ${listName.field} 改写成 ${listName[index].field}。 */
    private static void indexPlaceholders(XWPFTableRow row, String listName, int index) {
        Pattern pattern = Pattern.compile(
                "\\$\\{\\s*" + Pattern.quote(listName) + "\\.([\\w.]+)\\s*\\}");
        for (XWPFTableCell cell : row.getTableCells()) {
            for (XWPFParagraph para : cell.getParagraphs()) {
                for (XWPFRun run : para.getRuns()) {
                    String text = run.getText(0);
                    if (text == null || text.isEmpty()) {
                        continue;
                    }
                    Matcher m = pattern.matcher(text);
                    StringBuffer sb = new StringBuffer();
                    while (m.find()) {
                        String replacement = "${" + listName + "[" + index + "]." + m.group(1) + "}";
                        m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
                    }
                    m.appendTail(sb);
                    if (!sb.toString().equals(text)) {
                        run.setText(sb.toString(), 0);
                    }
                }
            }
        }
    }
}
