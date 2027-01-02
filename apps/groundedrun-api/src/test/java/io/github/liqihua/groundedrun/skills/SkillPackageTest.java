package io.github.liqihua.groundedrun.skills;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SkillPackageTest {
    private static final String MD = """
            ---
            name: sample
            description: |
              按照手册检查制度
            metadata:
              keywords: "差旅，出行"
              tags: "运营"
            ---
            原样保留 {{scope}} 和 $1
            """;

    private static byte[] archive(String extra, byte[] content, int mode) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipArchiveOutputStream(bytes)) {
            zip.putArchiveEntry(new ZipArchiveEntry("sample/SKILL.md"));
            zip.write(MD.getBytes(UTF_8));
            zip.closeArchiveEntry();
            var entry = new ZipArchiveEntry(extra);
            entry.setUnixMode(mode);
            zip.putArchiveEntry(entry);
            zip.write(content);
            zip.closeArchiveEntry();
        }
        return bytes.toByteArray();
    }

    @Test
    void parseBOMAndWindowsNewlinesAsLiteralText() {
        var skill = SkillPackage.parse("SKILL.md", ("\uFEFF" + MD.replace("\n", "\r\n")).getBytes(UTF_8));
        assertEquals("原样保留 {{scope}} 和 $1", skill.instructions());
        assertEquals(List.of("差旅", "出行"), skill.keywords());
        assertFalse(skill.zip());
    }

    @Test
    void onlyTextReferencesUnderOneRootAreIncluded() throws IOException {
        byte[] zip = archive("sample/references/usage.txt", "补充说明".getBytes(UTF_8), 0100644);
        var skill = SkillPackage.parse("sample.zip", zip);
        assertTrue(skill.instructions().endsWith("## references/usage.txt\n补充说明"));
        assertTrue(skill.zip());
    }

    @Test
    void rejectAmbiguousPathsSymlinksAndExcessiveExpansion() throws IOException {
        byte[] body = "sample".getBytes(UTF_8);
        String path = "sample/references/usage.md";
        for (byte[] data : List.of(archive(path,body,0120777), archive("sample/SKILL.md",body,0100644),
                archive("sample/../SKILL.md",body,0100644), archive("/references/y.md",body,0100644),
                archive("sample/references/dir/x.md",body,0100644), archive("sample/scripts/x.sh",body,0100644),
                archive(path,"x".repeat(70000).getBytes(UTF_8),0100644), archive(path,new byte[]{-1},0100644))) {
            assertThrows(ResponseStatusException.class, () -> SkillPackage.parse("skill.zip", data));
        }
    }

    @Test
    void rejectUnknownToolGrantsUnsafeYamlAndInvalidLengths() {
        for (var text : List.of(MD.replace("name:", "allowed-tools: shell\nname:"), MD.replace("sample", "bad--slug"),
                MD.replace("description:", "name: other\ndescription:"), MD.replace("sample", "!!java.lang.String x"),
                MD.replace("sample", "x".repeat(65)), MD.replace("运营", "a,,b"), MD + "x".repeat(4001)))
            assertThrows(ResponseStatusException.class, () -> SkillPackage.parse("SKILL.md", text.getBytes(UTF_8)));
    }
}
