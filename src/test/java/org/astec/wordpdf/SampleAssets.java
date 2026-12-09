/*
 * Copyright 2026 The word-pdf-generator Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.astec.wordpdf;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 测试/演示用的示例素材（不参与打包）：用 Java2D 画一个红色圆形印章 PNG。
 */
final class SampleAssets {

    private SampleAssets() {
    }

        /** 生成一个 320x320 透明底红色圆形印章，返回文件路径。 */
    static Path createSealPng(Path out) throws Exception {
        int size = 320;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        Color red = new Color(198, 18, 24);
        g.setColor(red);
        g.setStroke(new BasicStroke(9f));
        g.draw(new Ellipse2D.Float(16, 16, size - 32, size - 32));


        g.fill(star(size / 2f, size / 2f - 4, 42, 18));


        g.setFont(pickFont(Font.BOLD, 30));
        drawCentered(g, "示例物流有限公司", size / 2f, 74);
        g.setFont(pickFont(Font.BOLD, 26));
        drawCentered(g, "签章专用", size / 2f, 268);

        g.dispose();
        if (out.toAbsolutePath().getParent() != null) {
            Files.createDirectories(out.toAbsolutePath().getParent());
        }
        ImageIO.write(img, "png", out.toFile());
        return out;
    }

    private static Font pickFont(int style, int size) {
        String[] candidates = {"Microsoft YaHei", "SimHei", "PingFang SC", "Noto Sans CJK SC"};
        for (String name : candidates) {
            Font f = new Font(name, style, size);
            if (f.getFamily().equalsIgnoreCase(name)) {
                return f;
            }
        }
        return new Font(Font.SANS_SERIF, style, size);
    }

    private static void drawCentered(Graphics2D g, String text, float cx, float baseline) {
        int width = g.getFontMetrics().stringWidth(text);
        g.drawString(text, cx - width / 2f, baseline);
    }

    private static Path2D star(float cx, float cy, float outer, float inner) {
        Path2D.Float p = new Path2D.Float();
        for (int i = 0; i < 10; i++) {
            double r = (i % 2 == 0) ? outer : inner;
            double angle = -Math.PI / 2 + i * Math.PI / 5;
            float x = (float) (cx + r * Math.cos(angle));
            float y = (float) (cy + r * Math.sin(angle));
            if (i == 0) {
                p.moveTo(x, y);
            } else {
                p.lineTo(x, y);
            }
        }
        p.closePath();
        return p;
    }
}
