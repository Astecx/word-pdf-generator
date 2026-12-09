/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.data;

import java.io.IOException;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻量 JSON 工具：把 JSON 字符串 / 各种 JSON 对象转成组件需要的 {@code Map<String, Object>}，以及把数据反向序列化成 JSON。
 */
public final class JsonData {

    private JsonData() {}


    /**
     * 把 JSON 字符串解析成 Map。
     *
     * @throws IllegalArgumentException JSON 格式错误（异常信息带行列号与出错位置片段）
     */
    public static Map<String, Object> parse(String json) {
        if (json == null) {
            throw new IllegalArgumentException("JSON 内容不能为 null");
        }
        String text = json;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return new Parser(text).parseRoot();
    }

        /** 读取 JSON 文件（按 UTF-8，自动去 BOM）并解析。 */
    public static Map<String, Object> parseFile(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IOException("JSON 文件不存在: " + file);
        }
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        return parse(text);
    }

    /**
     * 把「类 JSON 的东西」统一转成数据 Map，便于一个入口接收多种输入：
     */
    public static Map<String, Object> of(Object source) {
        if (source == null) {
            return new LinkedHashMap<>();
        }
        if (source instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) source).entrySet()) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
            return out;
        }
        if (source instanceof CharSequence) {
            return parse(source.toString());
        }
        String text = String.valueOf(source);
        if (looksLikeJsonObject(text)) {
            return parse(text);
        }
        throw new IllegalArgumentException("无法把 " + source.getClass().getName()
                + " 转成数据 Map：请传 Map、JSON 字符串，或 toString() 返回 JSON 对象的类型"
                + "（如 Jackson ObjectNode / fastjson JSONObject）。");
    }

        /** 文本（去掉首尾空白后）是否以 {@code {} 开头，用于判断能否当 JSON 对象解析。 */
    public static boolean looksLikeJsonObject(String text) {
        if (text == null) {
            return false;
        }
        String t = text.trim();
        return t.startsWith("{");
    }


        /** 把数据序列化成单行 JSON 字符串，便于打日志或落盘。 */
    public static String toJson(Object value) {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, value);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void writeJson(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
            return;
        }
        if (v instanceof CharSequence || v instanceof Character) {
            writeString(sb, v.toString());
            return;
        }
        if (v instanceof Boolean) {
            sb.append(v);
            return;
        }
        if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                sb.append("null");
            } else {
                sb.append(v);
            }
            return;
        }
        if (v instanceof Number) {
            sb.append(v);
            return;
        }
        if (v instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<Object, Object> e : ((Map<Object, Object>) v).entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeString(sb, String.valueOf(e.getKey()));
                sb.append(':');
                writeJson(sb, e.getValue());
            }
            sb.append('}');
            return;
        }
        if (v instanceof Iterable) {
            sb.append('[');
            boolean first = true;
            for (Object item : (Iterable<Object>) v) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeJson(sb, item);
            }
            sb.append(']');
            return;
        }
        if (v.getClass().isArray()) {
            sb.append('[');
            int n = Array.getLength(v);
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                writeJson(sb, Array.get(v, i));
            }
            sb.append(']');
            return;
        }
        writeString(sb, String.valueOf(v));
    }

    private static void writeString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b");  break;
                case '\f': sb.append("\\f");  break;
                case '\n': sb.append("\\n");  break;
                case '\r': sb.append("\\r");  break;
                case '\t': sb.append("\\t");  break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }


    private static final class Parser {

        private final String s;
        private int pos;

        Parser(String s) {
            this.s = s;
        }

        Map<String, Object> parseRoot() {
            skipWhitespace();
            if (pos >= s.length()) {
                throw error("内容为空");
            }
            char c = s.charAt(pos);
            if (c == '[') {
                throw error("顶层必须是 JSON 对象 {...}；如果是数组，请包一层，例如 {\"items\": [...]}");
            }
            if (c != '{') {
                throw error("顶层必须是 JSON 对象 {...}，实际以 '" + c + "' 开头");
            }
            Object value = readValue();
            skipWhitespace();
            if (pos < s.length()) {
                throw error("JSON 结束后仍有多余内容");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) value;
            return map;
        }

        private Object readValue() {
            skipWhitespace();
            char c = peek();
            switch (c) {
                case '{': return readObject();
                case '[': return readArray();
                case '"': return readString();
                case 't': expect("true");  return Boolean.TRUE;
                case 'f': expect("false"); return Boolean.FALSE;
                case 'n': expect("null");  return null;
                default:
                    if (c == '-' || isDigit(c)) {
                        return readNumber();
                    }
                    throw error("无法识别的字符 '" + c + "'");
            }
        }

        private Map<String, Object> readObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++;
            skipWhitespace();
            if (peek() == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (peek() != '"') {
                    throw error("对象的键必须是双引号字符串");
                }
                String key = readString();
                skipWhitespace();
                if (peek() != ':') {
                    throw error("键 \"" + key + "\" 之后缺少冒号");
                }
                pos++;
                map.put(key, readValue());
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    pos++;
                    continue;
                }
                if (c == '}') {
                    pos++;
                    return map;
                }
                throw error("对象里缺少逗号或右花括号");
            }
        }

        private List<Object> readArray() {
            List<Object> list = new ArrayList<>();
            pos++;
            skipWhitespace();
            if (peek() == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(readValue());
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    pos++;
                    continue;
                }
                if (c == ']') {
                    pos++;
                    return list;
                }
                throw error("数组里缺少逗号或右方括号");
            }
        }

        private String readString() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (pos >= s.length()) {
                    throw error("字符串没有闭合");
                }
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c != '\\') {
                    if (c < 0x20) {
                        throw error("字符串里不能直接出现换行/制表符等控制字符，请用 \\n、\\t 转义");
                    }
                    sb.append(c);
                    continue;
                }
                if (pos >= s.length()) {
                    throw error("转义符 \\ 之后意外结束");
                }
                char esc = s.charAt(pos++);
                switch (esc) {
                    case '"':  sb.append('"');  break;
                    case '\\': sb.append('\\'); break;
                    case '/':  sb.append('/');  break;
                    case 'b':  sb.append('\b'); break;
                    case 'f':  sb.append('\f'); break;
                    case 'n':  sb.append('\n'); break;
                    case 'r':  sb.append('\r'); break;
                    case 't':  sb.append('\t'); break;
                    case 'u':
                        if (pos + 4 > s.length()) {
                            throw error("\\u 转义不足 4 位十六进制");
                        }
                        String hex = s.substring(pos, pos + 4);
                        try {
                            sb.append((char) Integer.parseInt(hex, 16));
                        } catch (NumberFormatException e) {
                            throw error("非法的 \\u 转义: " + hex);
                        }
                        pos += 4;
                        break;
                    default:
                        throw error("不支持的转义 \\" + esc);
                }
            }
        }

        private Object readNumber() {
            int start = pos;
            if (peek() == '-') {
                pos++;
            }
            int intDigits = 0;
            while (pos < s.length() && isDigit(s.charAt(pos))) {
                pos++;
                intDigits++;
            }
            boolean decimal = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                decimal = true;
                pos++;
                while (pos < s.length() && isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                decimal = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                while (pos < s.length() && isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            String text = s.substring(start, pos);
            if (intDigits == 0) {
                throw error("非法数字: " + text);
            }
            if (decimal) {


                try {
                    return new BigDecimal(text);
                } catch (NumberFormatException e) {
                    throw error("非法数字: " + text);
                }
            }
            try {
                long l = Long.parseLong(text);
                return (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) ? (Object) (int) l : (Object) l;
            } catch (NumberFormatException e) {
                try {
                    return new BigInteger(text);
                } catch (NumberFormatException ex) {
                    throw error("数字超出可表示范围: " + text);
                }
            }
        }

        private void expect(String literal) {
            if (!s.startsWith(literal, pos)) {
                throw error("期望 '" + literal + "'");
            }
            pos += literal.length();
        }

        private char peek() {
            if (pos >= s.length()) {
                throw error("JSON 意外结束");
            }
            return s.charAt(pos);
        }

        private void skipWhitespace() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

                /** 构造带「行:列 + 出错位置上下文」的异常，方便一眼定位 JSON 写错的地方。 */
        private IllegalArgumentException error(String message) {
            int line = 1;
            int col = 1;
            int upTo = Math.min(pos, s.length());
            for (int i = 0; i < upTo; i++) {
                if (s.charAt(i) == '\n') {
                    line++;
                    col = 1;
                } else {
                    col++;
                }
            }
            int from = Math.max(0, pos - 20);
            int to = Math.min(s.length(), pos + 20);
            String snippet = s.substring(from, to).replace("\n", "\\n").replace("\r", "\\r");
            String where = (from > 0 ? "..." : "") + snippet + (to < s.length() ? "..." : "");
            return new IllegalArgumentException("JSON 解析失败（第 " + line + " 行第 " + col
                    + " 列）: " + message + "；位置附近内容: " + where);
        }
    }
}
