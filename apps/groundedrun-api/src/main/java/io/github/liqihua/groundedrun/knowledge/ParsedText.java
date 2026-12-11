package io.github.liqihua.groundedrun.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Offsets address one immutable UTF-16 projection. A chunk never crosses a source location. */
record ParsedText(String text, List<TextSplitter.Chunk> chunks) {
    static final int MAX_CHARS = 4_000_000;

    static final class Builder {
        private final StringBuilder text = new StringBuilder();
        private final List<TextSplitter.Chunk> chunks = new ArrayList<>();

        void add(String source, String heading, Map<String, Object> location) {
            String block = source.replace('\0', ' ').strip();
            if (block.isEmpty()) return;
            if ((long) text.length() + block.length() + 2 > MAX_CHARS)
                throw new IllegalArgumentException("解析正文超过 400 万字符，请拆分文件");
            if (!text.isEmpty()) text.append("\n\n");
            int offset = text.length();
            text.append(block);
            for (var c : TextSplitter.split(block, false)) {
                if (chunks.size() >= 5000)
                    throw new IllegalArgumentException("解析结果超过 5000 个片段，请拆分文件");
                chunks.add(
                        new TextSplitter.Chunk(
                                c.id(),
                                heading,
                                offset + c.startOffset(),
                                offset + c.endOffset(),
                                location));
            }
        }

        ParsedText finish() {
            if (chunks.isEmpty()) throw new IllegalArgumentException("没有可提取的正文；扫描件请先进行 OCR");
            return new ParsedText(text.toString(), chunks);
        }
    }
}
