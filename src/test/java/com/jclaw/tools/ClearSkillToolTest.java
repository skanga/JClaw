package com.jclaw.tools;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ClearSkillToolTest {

    @Test
    void clearsActiveSkillScope() {
        ClearSkillTool tool = new ClearSkillTool();

        ToolResult result = tool.execute(Map.of());

        assertFalse(result.isError());
        assertEquals("Active skill cleared.", result.forLLM());
        assertEquals(Boolean.TRUE, result.metadata().get("cleared"));
    }
}
