/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
/**
 * Word 模板 → PDF 生成组件。
 *
 * <p>对外入口是 {@link org.astec.wordpdf.WordToPdfGenerator}，其余能力按职责分包：
 * <ul>
 *   <li>{@code org.astec.wordpdf.converter} —— DOCX 转 PDF</li>
 *   <li>{@code org.astec.wordpdf.template} —— 占位符替换与表格行扩展</li>
 *   <li>{@code org.astec.wordpdf.data} —— JSON / Map / Bean 数据适配</li>
 *   <li>{@code org.astec.wordpdf.pdf} —— PDF 合并、文字定位等基础操作</li>
 *   <li>{@code org.astec.wordpdf.stamp} —— 水印与图片印章</li>
 *   <li>{@code org.astec.wordpdf.sign} —— PDF 数字签名与验签</li>
 * </ul>
 */
package org.astec.wordpdf;
