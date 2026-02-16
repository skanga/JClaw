package com.jclaw.providers.backends.process;

import com.jclaw.runtime.ExecutionContext;
import java.util.List;

public interface ProcessRunner {
    ProcessResult run(
        String command,
        List<String> args,
        String stdin,
        String workingDirectory,
        ExecutionContext context
    ) throws Exception;

    record ProcessResult(int exitCode, String stdout, String stderr) {
        public ProcessResult {
            stdout = stdout == null ? "" : stdout;
            stderr = stderr == null ? "" : stderr;
        }
    }
}
