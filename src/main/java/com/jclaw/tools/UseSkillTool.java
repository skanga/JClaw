package com.jclaw.tools;

import com.jclaw.skills.LoadedSkill;
import com.jclaw.skills.SkillsLoader;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

public class UseSkillTool implements Tool {
    private final SkillsLoader skillsLoader;

    public UseSkillTool(SkillsLoader skillsLoader) {
        this.skillsLoader = skillsLoader;
    }

    @Override
    public java.util.List<java.nio.file.Path> filesystemTargets(Map<String, Object> args) throws java.io.IOException {
        return skillsLoader.skillFiles(com.jclaw.util.TextUtils.stringArg(args, "skill"));
    }

    @Override
    public java.util.List<java.nio.file.Path> additionalReadRoots() { return skillsLoader.skillRoots(); }

    @Override
    public String name() {
        return "use_skill";
    }

    @Override
    public String description() {
        return "Load a skill explicitly for subsequent skill-driven work.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "skill", Map.of(
                    "type", "string",
                    "description", "Name of the skill to activate"
                )
            ),
            "required", new String[] {"skill"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        Object rawSkill = args == null ? null : args.get("skill");
        if (!(rawSkill instanceof String skillName) || skillName.isBlank()) {
            return ToolResult.error("skill is required");
        }

        LoadedSkill skill = skillsLoader.findSkill(skillName.trim()).orElse(null);
        if (skill == null) {
            return ToolResult.error("skill '" + skillName + "' not found");
        }

        List<String> capabilities = skill.capabilities().stream()
            .sorted(Comparator.naturalOrder())
            .toList();
        String llmContent = """
            Skill loaded: %s
            Description: %s
            Capabilities: %s

            %s
            """.formatted(
            skill.name(),
            skill.description(),
            capabilities.isEmpty() ? "(none)" : String.join(", ", capabilities),
            skill.content()
        ).trim();

        return ToolResult.success(llmContent).withMetadata(Map.of(
            "skill", skill.name(),
            "capabilities", capabilities
        ));
    }
}
