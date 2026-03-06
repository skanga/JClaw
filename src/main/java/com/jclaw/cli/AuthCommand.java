package com.jclaw.cli;

import com.jclaw.auth.AuthStore;
import com.jclaw.auth.OpenAIOAuthService;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;

import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Scanner;

public final class AuthCommand {

    private AuthCommand() {}

    public static void run(String[] args) throws Exception {
        if (args.length < 2 || "--help".equals(args[1]) || "-h".equals(args[1])) {
            printHelp();
            return;
        }

        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "status" -> runStatus();
            case "login" -> runLogin(args);
            case "logout" -> runLogout(args);
            default -> printHelp();
        }
    }

    private static void runStatus() {
        CliUtils.loadConfigOrThrow(); // validate config exists
        Map<String, AuthStore.AuthCredential> credentials = AuthStore.loadCredentials();
        if (credentials.isEmpty()) {
            System.out.println("No authenticated providers.");
            System.out.println("Run: jclaw auth login --provider <name>");
            return;
        }

        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
        System.out.println("Authenticated Providers:");
        System.out.println("------------------------");
        credentials.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> {
                String providerName = entry.getKey();
                AuthStore.AuthCredential credential = entry.getValue();
                String status = "active";
                if (credential.isExpired()) {
                    status = "expired";
                } else if (credential.needsRefresh()) {
                    status = "needs refresh";
                }

                System.out.println("  " + providerName + ":");
                System.out.println("    Method: " + (credential.authMethod() == null ? "" : credential.authMethod()));
                System.out.println("    Status: " + status);
                if (credential.accountId() != null && !credential.accountId().isBlank()) {
                    System.out.println("    Account: " + credential.accountId());
                }
                if (credential.expiresAt() != null) {
                    System.out.println("    Expires: " + formatter.format(
                        credential.expiresAt().atZone(ZoneId.systemDefault()).toLocalDateTime()
                    ));
                }
            });
    }

    private static void runLogin(String[] args) throws Exception {
        Config config = CliUtils.loadConfigOrThrow();
        String provider = null;
        String token = null;
        String method = "token";
        String accountId = null;
        boolean useDeviceCode = false;
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--provider", "-p" -> {
                    if (i + 1 < args.length) {
                        provider = args[i + 1];
                        i++;
                    }
                }
                case "--token" -> {
                    if (i + 1 < args.length) {
                        token = args[i + 1];
                        i++;
                    }
                }
                case "--method" -> {
                    if (i + 1 < args.length) {
                        method = args[i + 1];
                        i++;
                    }
                }
                case "--account-id" -> {
                    if (i + 1 < args.length) {
                        accountId = args[i + 1];
                        i++;
                    }
                }
                case "--device-code" -> useDeviceCode = true;
            }
        }

        if (provider == null) {
            throw new IllegalArgumentException("auth login requires --provider");
        }

        String p = provider.toLowerCase(Locale.ROOT);
        if (useDeviceCode && !"openai".equals(p)) {
            throw new IllegalArgumentException("--device-code is only supported for provider openai");
        }

        if ("openai".equals(p) && (token == null || token.isBlank())) {
            Config.ProviderInfo openaiProvider = config.providers() == null ? null : config.providers().openai();
            OpenAIOAuthService oauthService = new OpenAIOAuthService(
                OpenAIOAuthService.openAIOAuthConfig(openaiProvider)
            );
            AuthStore.AuthCredential credential = useDeviceCode
                ? oauthService.loginDeviceCode()
                : oauthService.loginBrowser();

            Config updated = setProviderCredentials(config, provider, null, "oauth");
            AuthStore.saveCredential("openai", credential);
            ConfigLoader.save(ConfigLoader.getDefaultConfigPath(), updated);
            System.out.println("Set credentials for " + provider);
            if (credential.accountId() != null && !credential.accountId().isBlank()) {
                System.out.println("Account: " + credential.accountId());
            }
            return;
        }

        if (token == null || token.isBlank()) {
            System.out.print("Token for " + provider + ": ");
            token = new Scanner(System.in).nextLine();
        }
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Token is required");
        }

        Config updated = setProviderCredentials(config, provider, token, method);
        if ("openai".equals(p) || "anthropic".equals(p)) {
            AuthStore.saveCredential(
                p,
                new AuthStore.AuthCredential(token, method, accountId, null, null)
            );
        }
        ConfigLoader.save(ConfigLoader.getDefaultConfigPath(), updated);
        System.out.println("Set credentials for " + provider);
    }

    private static void runLogout(String[] args) throws IOException {
        Config config = CliUtils.loadConfigOrThrow();
        String provider = null;
        for (int i = 2; i < args.length; i++) {
            if (("--provider".equals(args[i]) || "-p".equals(args[i])) && i + 1 < args.length) {
                provider = args[i + 1];
                i++;
            }
        }

        Config updated;
        if (provider == null) {
            updated = clearAllProviderCredentials(config);
            AuthStore.deleteAll();
            System.out.println("Cleared credentials for all providers");
        } else {
            updated = setProviderCredentials(config, provider, null, null);
            String p = provider.toLowerCase(Locale.ROOT);
            if ("openai".equals(p) || "anthropic".equals(p)) {
                AuthStore.deleteCredential(p);
            }
            System.out.println("Cleared credentials for " + provider);
        }
        ConfigLoader.save(ConfigLoader.getDefaultConfigPath(), updated);
    }

    static void printHelp() {
        System.out.println("auth status");
        System.out.println("auth login --provider <name> --token <value> [--method <token|oauth>] [--account-id <id>]");
        System.out.println("auth login --provider openai [--device-code]");
        System.out.println("auth logout [--provider <name>]");
        System.out.println("Supported providers: anthropic, openai, openrouter, groq, zhipu, gemini, vllm, nvidia");
        System.out.println("--device-code is available for OpenAI OAuth in headless environments");
    }

    public static Config setProviderCredentials(
            Config config,
            String providerName,
            String apiKey,
            String authMethod
    ) {
        String p = providerName.toLowerCase(Locale.ROOT);
        Config.ProvidersConfig existing = config.providers() == null
            ? Config.ProvidersConfig.empty()
            : config.providers();

        Config.ProviderInfo anthropic = existing.anthropic();
        Config.ProviderInfo openai = existing.openai();
        Config.ProviderInfo openrouter = existing.openrouter();
        Config.ProviderInfo groq = existing.groq();
        Config.ProviderInfo zhipu = existing.zhipu();
        Config.ProviderInfo gemini = existing.gemini();
        Config.ProviderInfo vllm = existing.vllm();
        Config.ProviderInfo nvidia = existing.nvidia();
        Config.ProviderInfo githubCopilot = existing.githubCopilot();

        switch (p) {
            case "anthropic" -> anthropic = withCredentials(anthropic, apiKey, authMethod);
            case "openai" -> openai = withCredentials(openai, apiKey, authMethod);
            case "openrouter" -> openrouter = withCredentials(openrouter, apiKey, authMethod);
            case "groq" -> groq = withCredentials(groq, apiKey, authMethod);
            case "zhipu" -> zhipu = withCredentials(zhipu, apiKey, authMethod);
            case "gemini" -> gemini = withCredentials(gemini, apiKey, authMethod);
            case "vllm" -> vllm = withCredentials(vllm, apiKey, authMethod);
            case "nvidia" -> nvidia = withCredentials(nvidia, apiKey, authMethod);
            default -> throw new IllegalArgumentException("Unsupported provider: " + providerName);
        }

        return config.withProviders(new Config.ProvidersConfig(anthropic, openai, openrouter, groq, zhipu, gemini, vllm, nvidia, githubCopilot));
    }

    public static Config clearAllProviderCredentials(Config config) {
        Config.ProvidersConfig existing = config.providers();
        return config.withProviders(new Config.ProvidersConfig(
            clearCredential(existing == null ? null : existing.anthropic()),
            clearCredential(existing == null ? null : existing.openai()),
            clearCredential(existing == null ? null : existing.openrouter()),
            clearCredential(existing == null ? null : existing.groq()),
            clearCredential(existing == null ? null : existing.zhipu()),
            clearCredential(existing == null ? null : existing.gemini()),
            clearCredential(existing == null ? null : existing.vllm()),
            clearCredential(existing == null ? null : existing.nvidia()),
            clearCredential(existing == null ? null : existing.githubCopilot())
        ));
    }

    private static Config.ProviderInfo withCredentials(
        Config.ProviderInfo provider,
        String apiKey,
        String authMethod
    ) {
        return new Config.ProviderInfo(
            apiKey,
            base(provider),
            proxy(provider),
            authMethod,
            connectMode(provider),
            oauthClientId(provider),
            allowDangerousPermissions(provider)
        );
    }

    private static Config.ProviderInfo clearCredential(Config.ProviderInfo provider) {
        return new Config.ProviderInfo(
            null,
            base(provider),
            proxy(provider),
            null,
            connectMode(provider),
            oauthClientId(provider),
            allowDangerousPermissions(provider)
        );
    }

    private static String base(Config.ProviderInfo provider) {
        return provider == null ? null : provider.apiBase();
    }

    private static String proxy(Config.ProviderInfo provider) {
        return provider == null ? null : provider.proxy();
    }

    private static String connectMode(Config.ProviderInfo provider) {
        return provider == null ? null : provider.connectMode();
    }

    private static boolean allowDangerousPermissions(Config.ProviderInfo provider) {
        return provider != null && provider.allowDangerousPermissions();
    }

    private static String oauthClientId(Config.ProviderInfo provider) {
        return provider == null ? null : provider.oauthClientId();
    }
}
