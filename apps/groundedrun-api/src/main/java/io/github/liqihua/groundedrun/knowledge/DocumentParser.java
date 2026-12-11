package io.github.liqihua.groundedrun.knowledge;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.EncryptedDocumentException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipInputStream;

final class DocumentParser {
    static String extension(String name) {
        return name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    static ParsedText parse(String name, byte[] bytes) throws IOException {
        var result = new ParsedText.Builder();
        String ext = extension(name);
        try {
            switch (ext) {
                case "md", "txt" -> {
                    String text = new String(bytes, StandardCharsets.UTF_8);
                    var chunks = TextSplitter.split(text, ext.equals("md"));
                    if (chunks.isEmpty()) throw new IllegalArgumentException("文件没有可切分的正文");
                    return new ParsedText(text, chunks);
                }
                case "pdf" -> pdf(bytes, result);
                case "docx", "xlsx" -> {
                    checkPackage(bytes);
                    if (ext.equals("docx")) OfficeText.word(bytes, result);
                    else OfficeText.sheet(bytes, result, true);
                }
                case "doc" -> OfficeText.legacyWord(bytes, result);
                case "xls" -> OfficeText.sheet(bytes, result, false);
                default -> throw new IllegalArgumentException("不支持的文档格式");
            }
        } catch (EncryptedDocumentException | InvalidPasswordException e) {
            throw new IllegalArgumentException("文件已加密，请上传解除密码保护的版本", e);
        }
        return result.finish();
    }

    private static void checkPackage(byte[] bytes) throws IOException {
        // Bound total expanded input before POI constructs the OOXML object model.
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            byte[] buffer = new byte[16384];
            int count = 0;
            long expanded = 0;
            while (zip.getNextEntry() != null) {
                if (++count > 4096) throw new IllegalArgumentException("Office 文件包含过多条目，请拆分文件");
                int n;
                while ((n = zip.read(buffer)) != -1) {
                    expanded += n;
                    if (expanded > 48L * 1024 * 1024)
                        throw new IllegalArgumentException("Office 文件展开后超过 48 MiB，请拆分文件");
                }
            }
        }
    }

    private static void pdf(byte[] bytes, ParsedText.Builder result) throws IOException {
        try (var pdf = Loader.loadPDF(bytes)) {
            if (!pdf.getCurrentAccessPermission().canExtractContent())
                throw new IllegalArgumentException("PDF 未允许提取正文");
            if (pdf.getNumberOfPages() > 2000)
                throw new IllegalArgumentException("PDF 超过 2000 页，请拆分文件");
            var buffer = new PageBuffer();
            var stripper =
                    new PDFTextStripper() {
                        @Override
                        protected void endPage(PDPage page) throws IOException {
                            super.endPage(page);
                            result.add(
                                    buffer.page.toString(),
                                    "",
                                    Map.of("type", "pdf", "page", getCurrentPageNo()));
                            buffer.page.setLength(0);
                        }
                    };
            stripper.setSortByPosition(true);
            stripper.writeText(pdf, buffer);
        }
    }

    private static final class PageBuffer extends Writer {
        private final StringBuilder page = new StringBuilder();
        private long total;

        @Override
        public void write(char[] chars, int off, int len) {
            total += len;
            if (total > ParsedText.MAX_CHARS)
                throw new IllegalArgumentException("PDF 正文超过 400 万字符，请拆分文件");
            page.append(chars, off, len);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    }
}
