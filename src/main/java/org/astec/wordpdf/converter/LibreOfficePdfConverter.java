/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf.converter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * 使用 LibreOffice headless 把 DOCX 转成 PDF。
 */
public class LibreOfficePdfConverter implements PdfConverter {

        /** 默认转换超时（秒） */
    private static final long DEFAULT_TIMEOUT_SECONDS = 120;

    private final Path soffice;
    private final long timeoutSeconds;

    public LibreOfficePdfConverter() {
        this(detectSoffice(), DEFAULT_TIMEOUT_SECONDS);
    }

    public LibreOfficePdfConverter(Path soffice) {
        this(soffice, DEFAULT_TIMEOUT_SECONDS);
    }

    public LibreOfficePdfConverter(Path soffice, long timeoutSeconds) {
        this.soffice = soffice;
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public void convert(Path docxPath, Path pdfPath) throws IOException {
        if (soffice == null) {
            throw new IOException(
                    "未找到 LibreOffice。请安装后重试，或用 new LibreOfficePdfConverter(Path) 指定 soffice.exe 路径。");
        }
        if (!Files.isRegularFile(docxPath)) {
            throw new IOException("输入文件不存在: " + docxPath);
        }
        Path parent = pdfPath.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path tmpDir = Files.createTempDirectory("word2pdf-");
        Path profileDir = tmpDir.resolve("lo-profile-" + UUID.randomUUID());
        try {
            List<String> command = new ArrayList<>();
            command.add(soffice.toString());

            command.add("-env:UserInstallation=" + profileDir.toUri().toString());
            command.add("--headless");
            command.add("--norestore");
            command.add("--nodefault");
            command.add("--nolockcheck");
            command.add("--convert-to");
            command.add("pdf:writer_pdf_Export");
            command.add("--outdir");
            command.add(tmpDir.toString());
            command.add(docxPath.toAbsolutePath().toString());

            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            Process process = pb.start();

            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }

            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new IOException("LibreOffice 转换超时（" + timeoutSeconds + " 秒）: " + output);
            }
            if (process.exitValue() != 0) {
                throw new IOException("LibreOffice 转换失败，退出码 " + process.exitValue() + ": " + output);
            }


            String base = docxPath.getFileName().toString()
                    .replaceAll("(?i)\\.docx$", "");
            Path generated = tmpDir.resolve(base + ".pdf");
            if (!Files.isRegularFile(generated)) {
                try (Stream<Path> s = Files.list(tmpDir)) {
                    generated = s.filter(p -> p.toString().toLowerCase(Locale.ROOT).endsWith(".pdf"))
                            .findFirst()
                            .orElse(null);
                }
            }
            if (generated == null) {
                throw new IOException("未找到生成的 PDF。LibreOffice 输出: " + output);
            }

            Files.copy(generated, pdfPath, StandardCopyOption.REPLACE_EXISTING);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("LibreOffice 转换被中断", e);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

        /** 自动探测 soffice 可执行文件。 */
    private static Path detectSoffice() {
        List<String> candidates = new ArrayList<>();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            candidates.add("soffice.exe");
            candidates.add("C:\\Program Files\\LibreOffice\\program\\soffice.exe");
            candidates.add("C:\\Program Files (x86)\\LibreOffice\\program\\soffice.exe");
        } else if (os.contains("mac")) {
            candidates.add("soffice");
            candidates.add("/Applications/LibreOffice.app/Contents/MacOS/soffice");
        } else {
            candidates.add("soffice");
            candidates.add("/usr/bin/soffice");
            candidates.add("/usr/lib/libreoffice/program/soffice");
            candidates.add("/opt/libreoffice/program/soffice");
        }

        for (String candidate : candidates) {
            Path p = Paths.get(candidate);
            if (p.isAbsolute() && Files.isExecutable(p)) {
                return p;
            }
            if (!p.isAbsolute()) {
                Path fromPath = findOnPath(candidate);
                if (fromPath != null) {
                    return fromPath;
                }
            }
        }
        return null;
    }

    private static Path findOnPath(String exe) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) {
            return null;
        }
        for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
            Path p = Paths.get(dir, exe);
            if (Files.isExecutable(p)) {
                return p.toAbsolutePath();
            }
        }
        return null;
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted((a, b) -> b.getNameCount() - a.getNameCount())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {                        }
                    });
        } catch (IOException ignored) {        }
    }
}
