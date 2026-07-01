package com.sync.api.util;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

public class ImageUtils {

    private static final int THUMB_MAX_WIDTH = 360;
    private static final float JPEG_QUALITY  = 0.70f;

    /**
     * Draws a red circle + crosshair at the given normalized coordinates (nx, ny)
     * on a base64-encoded PNG/JPEG image and returns the annotated image as base64 PNG.
     * Returns the original unchanged on any error.
     */
    public static String annotateClick(String base64Input, double nx, double ny) {
        if (base64Input == null || base64Input.isEmpty()) return base64Input;
        try {
            byte[] inputBytes = Base64.getDecoder().decode(base64Input);
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(inputBytes));
            if (src == null) return base64Input;

            // Copy to INT_ARGB so Graphics2D drawing is always supported
            BufferedImage img = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
            Graphics2D gc = img.createGraphics();
            gc.drawImage(src, 0, 0, null);
            gc.dispose();

            int w = img.getWidth();
            int h = img.getHeight();
            int cx = (int) Math.round(nx * w);
            int cy = (int) Math.round(ny * h);
            int r  = Math.max(18, w / 40); // circle radius scales with image width

            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            // white halo for contrast on any background
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(r / 3.5f + 2));
            g.drawOval(cx - r, cy - r, r * 2, r * 2);
            g.drawLine(cx - r - 4, cy, cx + r + 4, cy);
            g.drawLine(cx, cy - r - 4, cx, cy + r + 4);

            // red circle + crosshair
            g.setColor(new Color(220, 30, 30));
            g.setStroke(new BasicStroke(r / 3.5f));
            g.drawOval(cx - r, cy - r, r * 2, r * 2);
            g.drawLine(cx - r - 4, cy, cx + r + 4, cy);
            g.drawLine(cx, cy - r - 4, cx, cy + r + 4);

            // small filled dot at center
            int dot = Math.max(3, r / 5);
            g.fillOval(cx - dot, cy - dot, dot * 2, dot * 2);

            g.dispose();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            java.util.logging.Logger.getLogger(ImageUtils.class.getName())
                    .warning("annotateClick failed: " + e.getMessage());
            return base64Input;
        }
    }

    /**
     * Decodes a base64-encoded PNG/JPEG image, resizes it so the width is at
     * most 360 px (preserving aspect ratio), re-encodes as JPEG at quality 0.70,
     * and returns the new base64 string.
     *
     * Returns the original string unchanged on any decoding or encoding error.
     */
    public static String resizeToThumbnail(String base64Input) {
        return resizeToWidth(base64Input, THUMB_MAX_WIDTH, JPEG_QUALITY);
    }

    /**
     * Decodes a base64-encoded PNG/JPEG image, resizes it so the width is at
     * most {@code maxWidth} px (preserving aspect ratio, never upscaling),
     * re-encodes as JPEG at the given quality, and returns the new base64 string.
     *
     * Returns the original string unchanged on any decoding or encoding error.
     */
    public static String resizeToWidth(String base64Input, int maxWidth, float quality) {
        if (base64Input == null || base64Input.isEmpty()) return base64Input;
        try {
            byte[] inputBytes = Base64.getDecoder().decode(base64Input);
            BufferedImage original = ImageIO.read(new ByteArrayInputStream(inputBytes));
            if (original == null) return base64Input;

            int origW = original.getWidth();
            int origH = original.getHeight();
            int newW  = origW <= maxWidth ? origW : maxWidth;
            int newH  = (int) Math.round((double) origH * newW / origW);

            BufferedImage resized = new BufferedImage(newW, newH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = resized.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                               RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(original, 0, 0, newW, newH, null);
            g.dispose();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.setOutput(ImageIO.createImageOutputStream(out));
            writer.write(null, new IIOImage(resized, null, null), param);
            writer.dispose();

            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            return base64Input;
        }
    }
}
