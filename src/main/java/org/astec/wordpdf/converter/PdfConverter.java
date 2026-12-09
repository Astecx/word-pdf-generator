/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.converter;

import java.io.IOException;
import java.nio.file.Path;

/**
 * DOCX -> PDF 转换器抽象。
 */
public interface PdfConverter {

    /**
     * @param docxPath 输入 docx 路径
     * @param pdfPath  输出 pdf 路径（父目录需已存在）
     */
    void convert(Path docxPath, Path pdfPath) throws IOException;
}
