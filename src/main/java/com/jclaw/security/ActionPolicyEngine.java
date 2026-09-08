package com.jclaw.security;

import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ActionPolicyEngine {
    private static final Set<String> WRITE_TOOLS = Set.of("write_file", "append_file", "edit_file");
    private static final Set<String> SHELL_WRITE_COMMANDS = Set.of(
        "rm", "mv", "cp", "chmod", "chown", "mkdir", "rmdir", "del", "move", "copy", "ren", "remove-item"
    );

    private final ActionPolicy policy;
    private final java.nio.file.Path workspace;

    public ActionPolicyEngine(ActionPolicy policy) {
        this(policy, java.nio.file.Path.of(""));
    }

    public ActionPolicyEngine(ActionPolicy policy, java.nio.file.Path workspace) {
        this.policy = policy == null ? ActionPolicy.defaults(null) : policy;
        this.workspace = workspace.toAbsolutePath().normalize();
    }

    /** Standalone evaluation; runtime callers pass an explicit shared request ledger. */
    public Evaluation evaluate(String toolName, Map<String, Object> args, String sessionKey) {
        return evaluateWithBudget(toolName, args, new ActionBudget());
    }

    public Evaluation evaluateWithBudget(String toolName, Map<String, Object> args, ActionBudget budget) {
        ActionType actionType = classify(toolName);
        if (actionType == null) {
            return new Evaluation(ActionDecision.ALLOW, "unrestricted tool");
        }

        String exceeded = budget == null ? null : budget.reserve(actionType, policy.budget());
        if (exceeded != null) return decisionOnBudget(exceeded);

        if (actionType == ActionType.SHELL_EXEC) {
            String command = args == null ? null : stringArg(args.get("command"));
            String executable = extractExecutable(command);
            if (executable == null || executable.isBlank()) {
                return new Evaluation(ActionDecision.DENY, "missing shell executable");
            }
            if (policy.shell().deny().contains(executable)) {
                return new Evaluation(ActionDecision.DENY, "shell command blocked by policy: " + executable);
            }
            if (!policy.shell().allow().isEmpty() && !policy.shell().allow().contains(executable)) {
                return new Evaluation(ActionDecision.DENY, "shell command not allowed by policy: " + executable);
            }
            if (policy.dryRun().enabled()
                && policy.dryRun().interceptShellWriteCommands()
                && SHELL_WRITE_COMMANDS.contains(executable)) {
                return new Evaluation(ActionDecision.DRY_RUN, "shell write command intercepted by dry-run: " + executable);
            }
            return new Evaluation(ActionDecision.ALLOW, "shell command allowed: " + executable);
        }

        if (WRITE_TOOLS.contains(normalizeTool(toolName))
            && policy.dryRun().enabled()
            && policy.dryRun().interceptWriteTools()) {
            return new Evaluation(ActionDecision.DRY_RUN, "write tool intercepted by dry-run");
        }

        return new Evaluation(ActionDecision.ALLOW, "tool allowed");
    }

    public Evaluation evaluatePath(java.nio.file.Path target) {
        return evaluatePath(target, java.util.List.of());
    }

    public Evaluation evaluatePath(java.nio.file.Path target, java.util.List<java.nio.file.Path> additionalReadRoots) {
        try {
            java.nio.file.Path real = canonical(target);
            for (String denied : policy.filesystem().deny()) {
                if (real.startsWith(canonical(workspace.resolve(denied))))
                    return new Evaluation(ActionDecision.DENY, "filesystem path denied: " + target);
            }
            if (!policy.filesystem().allow().isEmpty()) {
                boolean allowed = false;
                for (String rule : policy.filesystem().allow()) {
                    if (real.startsWith(canonical(workspace.resolve(rule)))) { allowed = true; break; }
                }
                if (!allowed) {
                    for (java.nio.file.Path root : additionalReadRoots) {
                        if (real.startsWith(canonical(root))) { allowed = true; break; }
                    }
                }
                if (!allowed) return new Evaluation(ActionDecision.DENY, "filesystem path not allowed: " + target);
            }
            return new Evaluation(ActionDecision.ALLOW, "filesystem path allowed");
        } catch (Exception e) {
            return new Evaluation(ActionDecision.DENY, "cannot authorize filesystem path: " + e.getMessage());
        }
    }

    private java.nio.file.Path canonical(java.nio.file.Path path) throws java.io.IOException {
        path = path.toAbsolutePath().normalize();
        java.nio.file.Path existing = path;
        while (existing != null && !java.nio.file.Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null) throw new java.io.IOException("no existing ancestor");
        return existing.toRealPath().resolve(existing.relativize(path)).normalize();
    }

    private Evaluation decisionOnBudget(String reason) {
        if ("dry_run".equalsIgnoreCase(policy.budget().onExceed())) {
            return new Evaluation(ActionDecision.DRY_RUN, reason);
        }
        return new Evaluation(ActionDecision.DENY, reason);
    }

    private ActionType classify(String toolName) {
        String normalized = normalizeTool(toolName);
        if ("exec".equals(normalized)) {
            return ActionType.SHELL_EXEC;
        }
        if (WRITE_TOOLS.contains(normalized)) {
            return ActionType.WRITE_FILE;
        }
        if ("read_file".equals(normalized) || "list_dir".equals(normalized)) {
            return ActionType.READ_FILE;
        }
        if ("web_fetch".equals(normalized) || "web_search".equals(normalized)) {
            return ActionType.WEB_FETCH;
        }
        return null;
    }

    private String extractExecutable(String command) {
        if (command == null || command.isBlank()) {
            return null;
        }
        return extractExecutable(command, tokenize(command), 0);
    }

    private String extractExecutable(String command, List<Token> tokens, int depth) {
        if (tokens == null || tokens.isEmpty() || depth > 4) {
            return null;
        }

        if (tokens.size() == 1) {
            String packed = maybePackedNestedCommand(tokens.getFirst().text());
            if (packed != null) {
                return extractExecutable(packed, tokenize(packed), depth + 1);
            }
        }

        String executable = normalizeExecutable(tokens.getFirst().text());
        if (isInvocationOperator(executable)) {
            String nested = sliceCommand(command, tokens, 1);
            return nested == null ? null : extractExecutable(nested, tokenize(nested), depth + 1);
        }
        if (isCmdWrapper(executable) && tokens.size() >= 3) {
            String cmdFlag = tokens.get(1).text();
            if (isCmdCommandFlag(cmdFlag)) {
                return extractExecutableFromNestedCommand(sliceCommand(command, tokens, 2), depth + 1);
            }
            if (isCmdInteractiveFlag(cmdFlag)) {
                return executable;
            }
        }

        int commandIndex = shellCommandIndex(executable, tokens);
        if (commandIndex >= 0 && commandIndex + 1 < tokens.size()) {
            return extractExecutableFromNestedCommand(sliceCommand(command, tokens, commandIndex + 1), depth + 1);
        }

        return executable;
    }

    private String normalizeTool(String toolName) {
        return toolName == null ? "" : toolName.trim().toLowerCase(Locale.ROOT);
    }

    private String stringArg(Object value) {
        return value == null ? null : value.toString();
    }

    private boolean isCmdWrapper(String executable) {
        return "cmd".equals(executable);
    }

    private boolean isCmdCommandFlag(String token) {
        return "/c".equalsIgnoreCase(token);
    }

    private boolean isCmdInteractiveFlag(String token) {
        return "/k".equalsIgnoreCase(token);
    }

    private boolean isInvocationOperator(String executable) {
        return "&".equals(executable) || ".".equals(executable);
    }

    private String extractExecutableFromNestedCommand(String nestedCommand, int depth) {
        if (nestedCommand == null || nestedCommand.isBlank()) {
            return null;
        }
        String cleaned = nestedCommand.trim();
        if (cleaned.startsWith("(") && cleaned.endsWith(")") && cleaned.length() > 2) {
            cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
        }
        return extractExecutable(cleaned, tokenize(cleaned), depth);
    }

    private int shellCommandIndex(String executable, List<Token> tokens) {
        if (Set.of("powershell", "pwsh").contains(executable)) {
            for (int i = 1; i < tokens.size(); i++) {
                String token = tokens.get(i).text();
                if ("-command".equalsIgnoreCase(token) || "-c".equalsIgnoreCase(token)) {
                    return i;
                }
            }
        }
        if (Set.of("sh", "bash", "zsh").contains(executable)) {
            for (int i = 1; i < tokens.size(); i++) {
                String token = tokens.get(i).text();
                if ("-c".equalsIgnoreCase(token) || "-lc".equalsIgnoreCase(token)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private String normalizeExecutable(String rawToken) {
        if (rawToken == null) {
            return null;
        }
        String value = rawToken.trim().toLowerCase(Locale.ROOT);
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (slash >= 0 && slash < value.length() - 1) {
            value = value.substring(slash + 1);
        }
        if (value.endsWith(".exe") || value.endsWith(".cmd") || value.endsWith(".bat")) {
            int dot = value.lastIndexOf('.');
            value = value.substring(0, dot);
        }
        return value;
    }

    private List<Token> tokenize(String command) {
        List<Token> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean escaping = false;
        int tokenStart = -1;

        for (int i = 0; i < command.length(); i++) {
            char ch = command.charAt(i);
            if (escaping) {
                if (tokenStart < 0) {
                    tokenStart = i;
                }
                current.append(ch);
                escaping = false;
                continue;
            }
            if (!inSingleQuote && ch == '\\' && shouldTreatBackslashAsEscape(command, i)) {
                if (tokenStart < 0) {
                    tokenStart = i;
                }
                escaping = true;
                continue;
            }
            if (!inDoubleQuote && ch == '\'') {
                if (tokenStart < 0) {
                    tokenStart = i;
                }
                inSingleQuote = !inSingleQuote;
                continue;
            }
            if (!inSingleQuote && ch == '"') {
                if (tokenStart < 0) {
                    tokenStart = i;
                }
                inDoubleQuote = !inDoubleQuote;
                continue;
            }
            if (!inSingleQuote && !inDoubleQuote && Character.isWhitespace(ch)) {
                if (!current.isEmpty()) {
                    tokens.add(new Token(current.toString(), tokenStart, i));
                    current.setLength(0);
                    tokenStart = -1;
                }
                continue;
            }
            if (tokenStart < 0) {
                tokenStart = i;
            }
            current.append(ch);
        }

        if (!current.isEmpty()) {
            tokens.add(new Token(current.toString(), tokenStart, command.length()));
        }
        return tokens;
    }

    private String sliceCommand(String command, List<Token> tokens, int fromIndex) {
        if (command == null || tokens == null || fromIndex < 0 || fromIndex >= tokens.size()) {
            return null;
        }
        int start = tokens.get(fromIndex).start();
        if (start < 0 || start >= command.length()) {
            return null;
        }
        return command.substring(start).trim();
    }

    private boolean shouldTreatBackslashAsEscape(String command, int index) {
        if (index < 0 || index >= command.length() - 1) {
            return false;
        }
        char next = command.charAt(index + 1);
        return Character.isWhitespace(next) || next == '"' || next == '\'' || next == '\\';
    }

    private String maybePackedNestedCommand(String token) {
        if (token == null || token.isBlank() || token.indexOf(' ') < 0) {
            return null;
        }
        String trimmed = token.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("& ")
            || trimmed.startsWith(". ")
            || lower.contains(".exe ")
            || lower.contains(".cmd ")
            || lower.contains(".bat ")
            || lower.contains(" -command ")
            || lower.contains(" -c ")
            || lower.contains(" -lc ")
            || lower.contains(" /c ")
            || lower.contains(" /k ")
            || trimmed.contains("\"")) {
            return trimmed;
        }
        return null;
    }

    private record Token(String text, int start, int end) {}

    public record Evaluation(ActionDecision decision, String reason) {}
}
