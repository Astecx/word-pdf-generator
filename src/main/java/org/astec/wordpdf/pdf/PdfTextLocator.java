/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.pdf;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 在 PDF 里按文字内容定位坐标，供电子印章"盖在某个字段旁边"用。
 */
public final class PdfTextLocator {

    private PdfTextLocator() {
    }

        /** 文字包围盒（PDF 坐标系）。 */
    public static final class Box {
        public final float left;
        public final float right;
        public final float bottom;
        public final float top;

        Box(float left, float right, float bottom, float top) {
            this.left = left;
            this.right = right;
            this.bottom = bottom;
            this.top = top;
        }

        public float centerX() {
            return (left + right) / 2f;
        }

        public float centerY() {
            return (bottom + top) / 2f;
        }

        public float width() {
            return right - left;
        }

        public float height() {
            return top - bottom;
        }

        @Override
        public String toString() {
            return String.format("Box[%.1f,%.1f - %.1f,%.1f]", left, bottom, right, top);
        }
    }

    /**
     * 在第 {@code pageIndex}（0 开始）页找关键词，找不到返回 null。
     */
    public static Box find(PDDocument doc, int pageIndex, String keyword) throws IOException {
        return find(doc, pageIndex, keyword, 1);
    }

    /**
     * 在第 {@code pageIndex} 页找关键词，并取第 {@code occurrence} 次出现的位置。
     */
    public static Box find(PDDocument doc, int pageIndex, String keyword, int occurrence)
            throws IOException {
        List<Box> all = findAll(doc, pageIndex, keyword);
        if (all.isEmpty()) {
            return null;
        }
        int index = occurrence > 0 ? occurrence - 1 : all.size() + occurrence;
        if (index < 0 || index >= all.size()) {
            return null;
        }
        return all.get(index);
    }

        /** 一页里关键词出现的所有位置（按内容流顺序）。 */
    public static List<Box> findAll(PDDocument doc, int pageIndex, String keyword) throws IOException {
        List<Box> boxes = new ArrayList<>();
        String needle = normalize(keyword);
        if (needle.isEmpty()) {
            return boxes;
        }

        Collector collector = new Collector();


        collector.setSortByPosition(false);
        collector.setStartPage(pageIndex + 1);
        collector.setEndPage(pageIndex + 1);
        collector.getText(doc);

        String haystack = collector.text.toString();
        List<TextPosition> owners = collector.owners;
        float pageHeight = doc.getPage(pageIndex).getMediaBox().getHeight();
        int at = haystack.indexOf(needle);
        while (at >= 0) {
            float left = Float.MAX_VALUE, right = -Float.MAX_VALUE;
            float bottom = Float.MAX_VALUE, top = -Float.MAX_VALUE;
            for (int i = at; i < at + needle.length(); i++) {
                TextPosition tp = owners.get(i);

                float glyphTop = pageHeight - tp.getYDirAdj();
                float glyphBottom = glyphTop - tp.getHeightDir();
                float glyphLeft = tp.getXDirAdj();
                float glyphRight = glyphLeft + tp.getWidthDirAdj();
                left = Math.min(left, glyphLeft);
                right = Math.max(right, glyphRight);
                bottom = Math.min(bottom, glyphBottom);
                top = Math.max(top, glyphTop);
            }
            boxes.add(new Box(left, right, bottom, top));
            at = haystack.indexOf(needle, at + 1);
        }
        return boxes;
    }

        /** 逐页找关键词，返回第一个命中的页码（0 开始），没有返回 -1。 */
    public static int findPage(PDDocument doc, String keyword) throws IOException {
        for (int i = 0; i < doc.getNumberOfPages(); i++) {
            if (find(doc, i, keyword) != null) {
                return i;
            }
        }
        return -1;
    }

    private static String normalize(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

        /** 收集每个字符及其位置，空白字符不入表，保证下标与关键词串一一对应。 */
    private static final class Collector extends PDFTextStripper {
        private final StringBuilder text = new StringBuilder();
        private final List<TextPosition> owners = new ArrayList<>();

        Collector() throws IOException {
            super();
        }

        @Override
        protected void writeString(String line, List<TextPosition> positions) {
            for (TextPosition tp : positions) {
                String u = tp.getUnicode();
                if (u == null) {
                    continue;
                }
                for (int i = 0; i < u.length(); i++) {
                    char c = u.charAt(i);
                    if (Character.isWhitespace(c)) {
                        continue;
                    }
                    text.append(Character.toLowerCase(c));
                    owners.add(tp);
                }
            }
        }
    }
}
