package com.jclaw.cli;

import com.jclaw.Main;
import com.jclaw.auth.AuthStore;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.util.TextUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class StatusCommand {

    private StatusCommand() {}

    public static void run() {
        Path configPath = ConfigLoader.getDefaultConfigPath();
        if (!Files.exists(configPath)) {
            System.out.println("Config missing: " + configPath);
            return;
        }

        try {
            Config config = ConfigLoader.load(configPath);
            System.out.println("jclaw " + Main.VERSION);
            System.out.println("Config: " + configPath);
            System.out.println("Workspace: " + config.workspacePath());
            System.out.println("Gateway: " + config.gateway().host() + ":" + config.gateway().port());
            System.out.println("Default provider: " + config.agents().defaults().provider());

            if (config.providers() != null) {
                System.out.println("Provider auth:");
                printProviderAuth("anthropic", config.providers().anthropic());
                printProviderAuth("openai", config.providers().openai());
                printProviderAuth("openrouter", config.providers().openrouter());
                printProviderAuth("groq", config.providers().groq());
                printProviderAuth("zhipu", config.providers().zhipu());
                printProviderAuth("gemini", config.providers().gemini());
                printProviderAuth("vllm", config.providers().vllm());
                printProviderAuth("nvidia", config.providers().nvidia());
            }

            if (config.channels() != null) {
                System.out.println("Channels:");
                System.out.println("  telegram: " + (config.channels().telegram() != null && config.channels().telegram().enabled()));
                System.out.println("  discord: " + (config.channels().discord() != null && config.channels().discord().enabled()));
                System.out.println("  slack: " + (config.channels().slack() != null && config.channels().slack().enabled()));
            }

            Path heartbeatFile = Path.of(config.workspacePath(), "HEARTBEAT.md");
            System.out.println("Heartbeat file: " + heartbeatFile + " (" + (Files.exists(heartbeatFile) ? "present" : "missing") + ")");
            Path cronStore = Path.of(config.workspacePath(), "cron", "jobs.json");
            System.out.println("Cron store: " + cronStore + " (" + (Files.exists(cronStore) ? "present" : "missing") + ")");
        } catch (IOException e) {
            System.err.println("Failed to load config: " + e.getMessage());
        }
    }

    static void printProviderAuth(String name, Config.ProviderInfo provider) {
        if (provider == null) {
            return;
        }
        boolean hasCredential = TextUtils.hasText(provider.apiKey()) || AuthStore.hasCredential(name);
        String key = hasCredential ? "set" : "not set";
        String method = TextUtils.hasText(provider.authMethod()) ? provider.authMethod() : "-";
        System.out.println("  " + name + ": key=" + key + ", method=" + method);
    }
}
