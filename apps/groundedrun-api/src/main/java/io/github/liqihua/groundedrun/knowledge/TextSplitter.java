package io.github.liqihua.groundedrun.knowledge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class TextSplitter {
    record Chunk(UUID id, String heading, int startOffset, int endOffset,
                 Map<String, Object> location) {}

    private static final Pattern LINE = Pattern.compile("([^\r\n]*)(?:\r\n|[\r\n]|$)");
    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})(?:[ \\t]+(.*)|$)");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)");
    private static final int MAX_LENGTH = 1600;

    // All offsets refer to the original Java/JavaScript UTF-16 string, end exclusive.
    static List<Chunk> split(String text, boolean markdown) {
        var chunks = new ArrayList<Chunk>();
        String[] titles = new String[6];
        String heading = "";
        String fence = null;
        int start = -1;
        int end = 0;
        Matcher lines = LINE.matcher(text);
        while (lines.find()) {
            String line = lines.group(1);
            String content = lines.start() == 0 && line.startsWith("\uFEFF") ? line.substring(1) : line;
            boolean blank = content.isBlank() && fence == null;
            Matcher title = HEADING.matcher(content);
            boolean isTitle = markdown && fence == null && title.matches();
            if (blank || isTitle) {
                append(chunks, text, heading, start, end);
                start = -1;
            }
            if (blank) continue;
            if (isTitle) {
                int level = title.group(1).length() - 1;
                Arrays.fill(titles, level, titles.length, null);
                String label = title.group(2) == null ? "" : title.group(2).strip();
                titles[level] = label.substring(0, label.offsetByCodePoints(0, Math.min(120, label.codePointCount(0, label.length()))));
                heading = Arrays.stream(titles).filter(t -> t != null && !t.isEmpty()).collect(Collectors.joining(" / "));
            }
            if (markdown) {
                Matcher marker = FENCE.matcher(content);
                if (marker.matches()) {
                    String run = marker.group(1);
                    if (fence == null) fence = run;
                    else if (run.startsWith(fence) && marker.group(2).isBlank()) fence = null;
                }
            }
            if (start < 0) start = lines.start();
            end = lines.end(1);
        }
        append(chunks, text, heading, start, end);
        return chunks;
    }

    private static void append(List<Chunk> chunks, String text, String heading, int start, int end) {
        if (start < 0) return;
        while (start < end) {
            if (chunks.size() >= 5000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单个文件最多支持 5000 个片段");
            int next = Math.min(start + MAX_LENGTH, end);
            if (next < end && Character.isLowSurrogate(text.charAt(next))) next--;
            chunks.add(new Chunk(UUID.randomUUID(), heading, start, next, Map.of("type", "text")));
            start = next;
        }
    }
}
