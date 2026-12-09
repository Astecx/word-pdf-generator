/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
/**
 * PDF 数字签名（PKI / PAdES）：
 * <ul>
 *   <li>{@link org.astec.wordpdf.sign.PdfDigitalSignature} —— 签名配置与执行</li>
 *   <li>{@link org.astec.wordpdf.sign.PdfSignatureField} —— 预置空白签名域</li>
 *   <li>{@link org.astec.wordpdf.sign.PdfSignatureVerifier} —— 验签</li>
 *   <li>{@link org.astec.wordpdf.sign.PdfRemoteSigner} —— 对接远程/第三方签名服务</li>
 *   <li>{@link org.astec.wordpdf.sign.PdfSelfSignedCertificate} —— 自签测试证书</li>
 * </ul>
 */
package org.astec.wordpdf.sign;
