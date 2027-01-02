package io.github.liqihua.groundedrun.skills;

import org.apache.commons.compress.archivers.zip.ZipFile;
import org.springframework.web.server.ResponseStatusException;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/** Declarative packages only. Never extract entries to disk, resolve URLs or evaluate templates. */
public record SkillPackage(String name, String description, List<String> keywords, List<String> tags,
                           String instructions, String manifest, boolean zip) {
    public static final int MAX_BYTES = 65536;
    private static final Set<String> FIELDS = Set.of("name", "description", "metadata", "license", "compatibility");
    private static final String SLUG = "[a-z0-9]+(?:-[a-z0-9]+)*";

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(BAD_REQUEST, message);
    }

    public static SkillPackage parse(String filename, byte[] bytes) {
        if (filename == null || bytes.length == 0 || bytes.length > MAX_BYTES)
            throw invalid("技能文件须为 1 至 65536 字节");
        boolean zip = filename.toLowerCase(Locale.ROOT).endsWith(".zip");
        if (!zip && !filename.toLowerCase(Locale.ROOT).endsWith(".md"))
            throw invalid("请上传 SKILL.md 或 ZIP 压缩包");
        try {
            var files = zip ? archive(bytes) : Map.of("SKILL.md", text(bytes));
            var manifests = files.keySet().stream().filter(p -> p.equals("SKILL.md") || p.endsWith("/SKILL.md")).toList();
            if (manifests.size() != 1) throw invalid("压缩包须有且仅有一个 SKILL.md");
            String path = manifests.getFirst();
            String md = files.get(path);
            int end = md.indexOf("\n---\n", 4);
            if (!md.startsWith("---\n") || end < 0 || end > 4096)
                throw invalid("请用两行 --- 包围 YAML，随后填写技能正文");
            var opts = new LoaderOptions();
            opts.setAllowDuplicateKeys(false);
            opts.setMaxAliasesForCollections(0);
            opts.setNestingDepthLimit(4);
            opts.setCodePointLimit(4096);
            Object parsed = new Yaml(new SafeConstructor(opts)).load(md.substring(4, end));
            if (!(parsed instanceof Map<?,?> yaml) || !FIELDS.containsAll(yaml.keySet()))
                throw invalid("仅支持 name、description、metadata、license 和 compatibility");
            for (var e : yaml.entrySet())
                if (!"metadata".equals(e.getKey()) && !(e.getValue() instanceof String))
                    throw invalid("技能属性必须为文本");
            if (yaml.values().stream().anyMatch(v -> v instanceof String s && s.indexOf(0) >= 0))
                throw invalid("属性不能包含空字符");
            if (!(yaml.get("name") instanceof String name) || name.length() > 64 || !name.matches(SLUG))
                throw invalid("name 须为 1 至 64 位小写字母或数字，可用单个连字符分隔");
            if (!(yaml.get("description") instanceof String desc) || desc.isBlank() || desc.length() > 1024)
                throw invalid("description 须为 1 至 1024 个字符");
            Object meta = yaml.containsKey("metadata") ? yaml.get("metadata") : Map.of();
            if (!(meta instanceof Map<?,?> metadata) || metadata.entrySet().stream()
                    .anyMatch(e -> !(e.getKey() instanceof String) || !(e.getValue() instanceof String)))
                throw invalid("metadata 的键和值须为文本");
            String prefix = path.substring(0, path.length() - "SKILL.md".length());
            if (!prefix.isEmpty() && !prefix.equals(name + "/")) throw invalid("顶层目录须与 name 一致");
            String body = md.substring(end + 5).strip();
            if (body.isEmpty()) throw invalid("请填写技能正文");
            var instructions = new StringBuilder(body);
            int refs = 0;
            for (var file : files.entrySet()) {
                var key = file.getKey();
                if (key.equals(path) || key.equals(prefix) || key.equals(prefix + "references/")) continue;
                if (!key.startsWith(prefix) || !key.substring(prefix.length()).matches("references/[a-zA-Z0-9_-]{1,64}\\.(md|txt)")
                        || ++refs > 4) throw invalid("仅支持 SKILL.md 和 references 下最多四份 Markdown 或 TXT 文本");
                instructions.append("\n\n## ").append(key.substring(prefix.length())).append("\n").append(file.getValue());
            }
            if (instructions.length() > 4000) throw invalid("正文和参考资料合计不能超过 4000 字符");
            return new SkillPackage(name, desc.strip(), terms(metadata.get("keywords")), terms(metadata.get("tags")),
                    instructions.toString(), md, zip);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (IOException | RuntimeException malformed) {
            throw invalid("请检查 ZIP 格式、UTF-8 编码和 YAML 内容");
        }
    }

    private static List<String> terms(Object value) {
        if (value == null) return List.of();
        var terms = Arrays.stream(value.toString().split("[,，]", -1)).map(String::strip).distinct().toList();
        if (terms.size() > 12 || terms.stream().anyMatch(t -> t.isEmpty() || t.length() > 48 || t.codePoints().anyMatch(Character::isISOControl)))
            throw invalid("关键词和标签分别最多 12 个，每个 1 至 48 字符，用逗号分隔");
        return terms;
    }

    private static String text(byte[] data) throws IOException {
        var s = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString().replace("\r\n", "\n");
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        if (s.isBlank() || s.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t'))
            throw invalid("请使用非空 UTF-8 纯文本");
        return s;
    }

    private static Map<String,String> archive(byte[] bytes) throws IOException {
        var files = new TreeMap<String,String>();
        var seen = new HashSet<String>();
        // Cross-check central directory with local entries. ZipInputStream verifies size and CRC on EOF.
        try (var central = ZipFile.builder().setByteArray(bytes).get();
             var input = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            var entries = central.getEntriesInPhysicalOrder();
            int remaining = MAX_BYTES;
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                int type = entry.getUnixMode() & 0170000;
                if (seen.size() >= 7 || !seen.add(name.toLowerCase(Locale.ROOT))
                        || !name.matches("[A-Za-z0-9_./-]{1,160}") || name.startsWith("/") || name.contains("..")
                        || type != 0 && type != (entry.isDirectory() ? 0040000 : 0100000)
                        || entry.getGeneralPurposeBit().usesEncryption() || entry.getSize() > remaining)
                    throw invalid("压缩包包含重复路径、特殊文件或超出限制");
                ZipEntry local = input.getNextEntry();
                if (local == null || !name.equals(local.getName())) throw invalid("压缩包文件目录不一致");
                byte[] content = input.readNBytes(remaining + 1);
                if (content.length > remaining || content.length != entry.getSize() || local.getCrc() != entry.getCrc()
                        || entry.isDirectory() && content.length != 0) throw invalid("压缩包大小或校验值异常");
                remaining -= content.length;
                files.put(name, entry.isDirectory() ? "" : text(content));
            }
            if (input.getNextEntry() != null) throw invalid("压缩包包含额外条目");
        }
        return files;
    }
}
