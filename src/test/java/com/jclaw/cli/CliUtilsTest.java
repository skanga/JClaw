package com.jclaw.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CliUtilsTest {

    @Test
    void expandHomeHandlesTildeAndNull(@TempDir Path tempDir) {
        String home = System.getProperty("user.home");
        assertEquals(Path.of(home), CliUtils.expandHome("~"));
        assertEquals(Path.of(home, "folder"), CliUtils.expandHome("~/folder"));
        assertEquals(Path.of(home), CliUtils.expandHome(null));
    }

    @Test
    void parseGatewayCommandOptionsReadsFlags() {
        CliUtils.GatewayCommandOptions opts = CliUtils.parseGatewayCommandOptions(new String[]{"gateway", "--debug", "--allow-insecure-http"});
        assertTrue(opts.debug());
        assertTrue(opts.allowInsecureHttp());
    }

    @Test
    void parseAgentCommandOptionsValidatesArgs() {
        CliUtils.AgentCommandOptions opts = CliUtils.parseAgentCommandOptions(new String[]{"agent", "--message", "hi", "--session", "cli:1"});
        assertEquals("hi", opts.message());
        assertEquals("cli:1", opts.sessionKey());
        assertFalse(opts.debug());
    }

    @Test
    void parsePositiveIntRejectsZero() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () ->
            CliUtils.parsePositiveInt(new String[]{"cmd", "--limit", "0"}, 1, "--limit")
        );
        assertTrue(ex.getMessage().contains("must be > 0"));
    }
}
