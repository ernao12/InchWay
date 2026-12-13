package com.inchway.server.ai;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PythonAiAdapterTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("读出打码图（base64）和 pHash（16 位十六进制，按无符号位模式存成 long）")
    void parsesPhotoArtifacts() {
        ObjectNode root = mapper.createObjectNode();
        root.put("redacted_image", Base64.getEncoder().encodeToString(new byte[] {1, 2, 3}));
        root.put("phash", "ffffffffffffffff");
        PhotoArtifacts p = PythonAiAdapter.photoArtifacts(root);
        assertArrayEquals(new byte[] {1, 2, 3}, p.redactedJpeg());
        assertEquals(-1L, p.phash());

        root.put("phash", "00000000000000ff");
        assertEquals(255L, PythonAiAdapter.photoArtifacts(root).phash());
    }

    @Test
    @DisplayName("缺字段或格式不对时当作没有，不影响识别结果")
    void ignoresMissingOrMalformed() {
        assertNull(PythonAiAdapter.photoArtifacts(mapper.createObjectNode()));
        ObjectNode root = mapper.createObjectNode();
        root.put("redacted_image", "这不是 base64");
        root.put("phash", "xyz");
        assertNull(PythonAiAdapter.photoArtifacts(root));

        root.put("phash", "0123456789abcdef");
        PhotoArtifacts onlyHash = PythonAiAdapter.photoArtifacts(root);
        assertNull(onlyHash.redactedJpeg());
        assertEquals(0x0123456789abcdefL, onlyHash.phash());
    }
}
