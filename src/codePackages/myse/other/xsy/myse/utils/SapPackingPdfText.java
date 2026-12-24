package other.xsy.myse.utils;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 修复部分 SAP 装箱单把 GBK 中文交给 Helvetica 显示的问题。 */
public final class SapPackingPdfText {

    private static final Charset GBK = Charset.forName("GBK");
    private static final Pattern FOOTER = Pattern.compile("(?m)^startxref\\s+(\\d+)\\s+%%EOF\\s*\\z");
    private static final Pattern PAGE = Pattern.compile("(?ms)^\\d+\\s+0\\s+obj\\s*<<\\s*/Type\\s*/Page\\b(.*?)^endobj\\b");
    private static final Pattern FONT_RESOURCES = Pattern.compile("(?s)/Font\\s*<<(.*?)>>");
    private static final Pattern FONT_REFERENCE = Pattern.compile("/(F\\d+)\\s+(\\d+)\\s+0\\s+R\\b");
    private static final Pattern CONTENT_REFERENCE = Pattern.compile("/Contents\\s+(\\d+)\\s+0\\s+R\\b");
    private static final Pattern STREAM = Pattern.compile("(?m)^stream(?:\\r\\n|\\n|\\r)");
    private static final Pattern END_STREAM = Pattern.compile("(?:\\r\\n|\\n|\\r)?endstream\\b");
    private static final Pattern LENGTH = Pattern.compile("/Length\\s+(\\d+)(\\s+0\\s+R\\b)?");
    private static final Pattern INTEGER_OBJECT = Pattern.compile("\\s*(\\d+)\\s*");
    private static final Pattern TEXT_COMMAND = Pattern.compile(
            "/(F\\d+)\\s+([0-9.]+)\\s+Tf\\b"
                    + "|(\\bBT\\s+[-.\\d]+\\s+[-.\\d]+\\s+Td\\s+(?:[-.\\d]+\\s+Tw\\s+)?)"
                    + "<([0-9A-Fa-f\\s]+)>(\\s*Tj\\s+)ET\\b");
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
    private static final Pattern XREF_ENTRY = Pattern.compile("(?m)^(\\d{10})(?=[ \\t]+\\d{5}[ \\t]+n\\b)");

    private SapPackingPdfText() {
    }

    /** 只处理带有指定字体组合的单页 SAP 装箱单。其他 PDF 保留原件。 */
    public static byte[] repair(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        Matcher footer = FOOTER.matcher(text);
        if (!footer.find()) {
            return pdf;
        }
        try {
            int xrefOffset = Integer.parseInt(footer.group(1));
            if (xrefOffset >= footer.start() || !text.startsWith("xref", xrefOffset)) {
                return pdf;
            }
            int trailer = text.indexOf("trailer", xrefOffset);
            if (trailer < 0 || trailer >= footer.start()) {
                return pdf;
            }
            String trailerText = text.substring(trailer, footer.start());
            if (trailerText.contains("/Prev") || trailerText.contains("/XRefStm")
                    || trailerText.contains("/Encrypt")) {
                return pdf;
            }

            Matcher page = PAGE.matcher(text).region(0, xrefOffset);
            if (!page.find()) {
                return pdf;
            }
            String pageBody = page.group(1);
            if (page.find()) {
                return pdf;
            }
            Matcher fontResources = FONT_RESOURCES.matcher(pageBody);
            Matcher contentRef = CONTENT_REFERENCE.matcher(pageBody);
            if (!fontResources.find() || !contentRef.find()) {
                return pdf;
            }

            Set<String> latinFonts = new HashSet<>();
            String cjkFont = null;
            Matcher fonts = FONT_REFERENCE.matcher(fontResources.group(1));
            while (fonts.find()) {
                Matcher font = object(text, fonts.group(2), xrefOffset);
                if (!font.find()) {
                    continue;
                }
                String definition = font.group(1);
                if (definition.contains("%Devtype CNSAPWIN Font HELVE")
                        && definition.contains("/Subtype /Type1")
                        && definition.contains("/BaseFont /Helvetica")) {
                    latinFonts.add(fonts.group(1));
                } else if (definition.contains("%Devtype CNSAPWIN Font CNSONG")
                        && definition.contains("/Subtype /Type0")
                        && definition.contains("/Encoding /UniGB-UTF16-H")) {
                    cjkFont = fonts.group(1);
                }
            }
            if (latinFonts.isEmpty() || cjkFont == null) {
                return pdf;
            }

            return repairPageStream(pdf, text, xrefOffset, trailer, footer, contentRef.group(1), latinFonts, cjkFont);
        } catch (NumberFormatException e) {
            return pdf;
        }
    }

    private static byte[] repairPageStream(byte[] original, String text, int xrefOffset, int trailer, Matcher footer,
                                           String contentId, Set<String> latinFonts, String cjkFont) {
        Matcher content = object(text, contentId, xrefOffset);
        if (!content.find()) {
            return original;
        }
        Matcher stream = STREAM.matcher(text).region(content.start(1), content.end(1));
        if (!stream.find() || text.substring(content.start(1), stream.start()).contains("/Filter")) {
            return original;
        }
        Matcher length = LENGTH.matcher(text).region(content.start(1), stream.start());
        if (!length.find()) {
            return original;
        }
        if (length.group(2) != null) {
            Matcher lengthObject = object(text, length.group(1), xrefOffset);
            if (!lengthObject.find()) {
                return original;
            }
            length = INTEGER_OBJECT.matcher(text).region(lengthObject.start(1), lengthObject.end(1));
            if (!length.matches()) {
                return original;
            }
        }
        int contentStart = stream.end();
        int contentLength = Integer.parseInt(length.group(1));
        if (contentLength > content.end(1) - contentStart) {
            return original;
        }
        int contentEnd = contentStart + contentLength;
        if (!END_STREAM.matcher(text).region(contentEnd, content.end(1)).lookingAt()) {
            return original;
        }

        String before = text.substring(contentStart, contentEnd);
        String after = repairTextRuns(before, latinFonts, cjkFont);
        if (before.equals(after)) {
            return original;
        }

        // 沿用原交叉引用表，只平移这两处编辑影响的偏移，图片和其他对象的字节保持原样。
        int lengthStart = length.start(1);
        int lengthEnd = length.end(1);
        if (lengthStart >= contentStart && lengthStart < contentEnd) {
            return original;
        }
        String newLength = Integer.toString(after.length());
        int streamShift = after.length() - contentLength;
        int lengthShift = newLength.length() - (lengthEnd - lengthStart);
        StringBuilder body = new StringBuilder(text.substring(0, xrefOffset));
        if (lengthStart < contentStart) {
            body.replace(contentStart, contentEnd, after);
            body.replace(lengthStart, lengthEnd, newLength);
        } else {
            body.replace(lengthStart, lengthEnd, newLength);
            body.replace(contentStart, contentEnd, after);
        }
        int newXref = body.length();
        Matcher entries = XREF_ENTRY.matcher(text.substring(xrefOffset, trailer));
        if (!entries.find()) {
            return original;
        }
        StringBuffer updatedEntries = new StringBuffer();
        do {
            int offset = Integer.parseInt(entries.group(1));
            if (offset >= xrefOffset) {
                return original;
            }
            int shift = (offset > contentStart ? streamShift : 0) + (offset > lengthStart ? lengthShift : 0);
            entries.appendReplacement(updatedEntries, String.format(Locale.ROOT, "%010d", offset + shift));
        } while (entries.find());
        entries.appendTail(updatedEntries);
        return body.append(updatedEntries).append(text, trailer, footer.start(1)).append(newXref)
                .append(text, footer.end(1), text.length()).toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static Matcher object(String text, String objectId, int xrefOffset) {
        return Pattern.compile("(?ms)^" + objectId + "\\s+0\\s+obj\\b(.*?)^endobj\\b")
                .matcher(text).region(0, xrefOffset);
    }

    private static String repairTextRuns(String stream, Set<String> latinFonts, String cjkFont) {
        Matcher commands = TEXT_COMMAND.matcher(stream);
        String activeFont = null;
        String fontSize = null;
        StringBuffer result = new StringBuffer();
        while (commands.find()) {
            if (commands.group(1) != null) {
                activeFont = commands.group(1);
                fontSize = commands.group(2);
            } else if (latinFonts.contains(activeFont)) {
                String chinese = decodeGbkText(commands.group(4));
                if (chinese != null) {
                    String replacement = commands.group(3) + "/" + cjkFont + " " + fontSize + " Tf "
                            + "<" + utf16Hex(chinese) + ">" + commands.group(5)
                            + "/" + activeFont + " " + fontSize + " Tf ET";
                    commands.appendReplacement(result, Matcher.quoteReplacement(replacement));
                }
            }
        }
        return commands.appendTail(result).toString();
    }

    private static String decodeGbkText(String hex) {
        String digits = hex.replaceAll("\\s+", "");
        if (digits.length() % 2 != 0) {
            return null;
        }
        byte[] bytes = new byte[digits.length() / 2];
        boolean hasHighByte = false;
        for (int i = 0; i < bytes.length; i++) {
            int value = Integer.parseInt(digits.substring(2 * i, 2 * i + 2), 16);
            bytes[i] = (byte) value;
            hasHighByte |= value >= 128;
        }
        if (!hasHighByte) {
            return null;
        }
        try {
            String decoded = GBK.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return HAN.matcher(decoded).find() ? decoded : null;
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static String utf16Hex(String text) {
        StringBuilder hex = new StringBuilder(text.length() * 4);
        for (byte value : text.getBytes(StandardCharsets.UTF_16BE)) {
            hex.append(Character.forDigit((value & 0xff) >>> 4, 16));
            hex.append(Character.forDigit(value & 0xf, 16));
        }
        return hex.toString();
    }
}
