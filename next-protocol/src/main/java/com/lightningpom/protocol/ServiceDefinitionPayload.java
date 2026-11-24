package com.lightningpom.protocol;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The complete definition frame 70 carries (M14). It is also the agent's cached last word: the control plane is
 * the source of truth and the agent never invents a definition it was not sent.
 *
 * <p>M14-1 fixed the wire shape; M14-2 owns the three launchers. The shape already says which mode is demanded,
 * so an old agent cannot silently run a JAR definition as a shell command: the mode is required and the matching
 * launch field is required. A SCRIPT definition carries the rendered script body in {@code command} (the control
 * plane resolves the script-library row before sending, the same rendering M3 dispatch uses) because the cached
 * definition must be enough to relaunch offline; {@code scriptId} stays as provenance, not a fetch key.
 *
 * <p>Environment values may be operator secrets (the control plane stores them in its envelope). This record
 * therefore redacts them from {@code toString}; the frame itself has to carry the values to the agent.
 */
public record ServiceDefinitionPayload(
        String serviceId,
        String agentId,
        String name,
        ServiceRunMode runMode,
        String mainClass,
        String jvmArgs,
        String args,
        String command,
        String scriptId,
        String workingDirectory,
        Map<String, String> environment,
        ServiceRestartPolicy restartPolicy,
        boolean autoStart,
        long logMaxBytes,
        int logKeepFiles,
        long version,
        ServiceProbe probe) {

    public static final int MAX_NAME_CHARS = 128;
    public static final int MAX_CLASS_CHARS = 255;
    public static final int MAX_JVM_ARGS_CHARS = 2_048;
    public static final int MAX_ARGS_CHARS = 4_096;
    public static final int MAX_COMMAND_CHARS = 65_536;
    public static final int MAX_WORKING_DIRECTORY_CHARS = 512;
    public static final int MAX_ENVIRONMENT_ENTRIES = 32;
    public static final int MAX_ENV_KEY_CHARS = 128;
    public static final int MAX_ENV_VALUE_CHARS = 2_048;
    public static final long MIN_LOG_BYTES = 1_024;
    public static final long MAX_LOG_BYTES = 1L << 30;
    public static final int MAX_LOG_KEEP_FILES = 50;
    public static final int MAX_VERSION = Integer.MAX_VALUE;

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final Pattern ENV_KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");

    public ServiceDefinitionPayload {
        requireUuid(serviceId, "serviceId");
        requireUuid(agentId, "agentId");
        Objects.requireNonNull(name, "name");
        if (name.isBlank() || name.length() > MAX_NAME_CHARS) {
            throw new IllegalArgumentException("name must be 1 to " + MAX_NAME_CHARS + " characters");
        }
        WireText.requireNoControl(name, "name");
        Objects.requireNonNull(runMode, "runMode");
        Objects.requireNonNull(restartPolicy, "restartPolicy");
        if (version < 1 || version > MAX_VERSION) {
            throw new IllegalArgumentException("version must be positive");
        }
        if (logMaxBytes < MIN_LOG_BYTES || logMaxBytes > MAX_LOG_BYTES) {
            throw new IllegalArgumentException("logMaxBytes is outside the supported range");
        }
        if (logKeepFiles < 1 || logKeepFiles > MAX_LOG_KEEP_FILES) {
            throw new IllegalArgumentException("logKeepFiles is outside the supported range");
        }
        switch (runMode) {
            case JAR -> requireText(mainClass, "a JAR service needs a mainClass", MAX_CLASS_CHARS);
            case FILE -> requireScriptText(command, "a FILE service needs a command");
            case SCRIPT -> {
                requireUuid(scriptId, "scriptId");
                requireScriptText(command, "a SCRIPT service needs the rendered script body in command");
            }
        }
        requireText(workingDirectory, "workingDirectory", MAX_WORKING_DIRECTORY_CHARS);
        requireOptional(jvmArgs, MAX_JVM_ARGS_CHARS, "jvmArgs");
        requireOptional(args, MAX_ARGS_CHARS, "args");
        requireOptionalScriptText(command);
        requireOptional(mainClass, MAX_CLASS_CHARS, "mainClass");
        environment = environment == null ? Map.of() : Map.copyOf(environment);
        if (environment.size() > MAX_ENVIRONMENT_ENTRIES) {
            throw new IllegalArgumentException("environment has too many entries");
        }
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            if (entry.getKey() == null
                    || entry.getKey().length() > MAX_ENV_KEY_CHARS
                    || !ENV_KEY.matcher(entry.getKey()).matches()) {
                throw new IllegalArgumentException("environment keys are shell-safe names");
            }
            if (entry.getValue() == null || entry.getValue().length() > MAX_ENV_VALUE_CHARS) {
                throw new IllegalArgumentException("environment values are bounded");
            }
            if (entry.getValue().indexOf('\0') >= 0) {
                throw new IllegalArgumentException("environment values cannot contain NUL");
            }
        }
        probe = probe == null ? ServiceProbe.none() : probe;
    }

    /** M14-1's minimal shape for tests and for a definition that names no optional launch override. */
    public ServiceDefinitionPayload(
            String serviceId,
            String agentId,
            String name,
            ServiceRunMode runMode,
            String command,
            String workingDirectory,
            ServiceRestartPolicy restartPolicy,
            long version) {
        this(
                serviceId,
                agentId,
                name,
                runMode,
                runMode == ServiceRunMode.JAR ? "Main" : null,
                null,
                null,
                command,
                runMode == ServiceRunMode.SCRIPT ? serviceId : null,
                workingDirectory,
                Map.of(),
                restartPolicy,
                false,
                10L * 1024 * 1024,
                5,
                version,
                ServiceProbe.none());
    }

    /** The M14 shape: a definition with no probe. Every older caller and cached row keeps working. */
    public ServiceDefinitionPayload(
            String serviceId,
            String agentId,
            String name,
            ServiceRunMode runMode,
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            String scriptId,
            String workingDirectory,
            Map<String, String> environment,
            ServiceRestartPolicy restartPolicy,
            boolean autoStart,
            long logMaxBytes,
            int logKeepFiles,
            long version) {
        this(
                serviceId,
                agentId,
                name,
                runMode,
                mainClass,
                jvmArgs,
                args,
                command,
                scriptId,
                workingDirectory,
                environment,
                restartPolicy,
                autoStart,
                logMaxBytes,
                logKeepFiles,
                version,
                ServiceProbe.none());
    }

    /** The environment is the one field whose values are never printed. */
    @Override
    public String toString() {
        return "ServiceDefinitionPayload[serviceId=" + serviceId + ", agentId=" + agentId + ", name=" + name
                + ", runMode=" + runMode + ", version=" + version + ", probe=" + probe.kind()
                + ", environment=redacted]";
    }

    public Map<String, String> environmentCopy() {
        return new LinkedHashMap<>(environment);
    }

    private static void requireUuid(String value, String field) {
        Objects.requireNonNull(value, field);
        if (!value.matches(UUID_SHAPE)) {
            throw new IllegalArgumentException(field + " must be a UUID");
        }
    }

    private static void requireText(String value, String message, int max) {
        if (value == null || value.isBlank() || value.length() > max) {
            throw new IllegalArgumentException(message);
        }
        WireText.requireNoControl(value, message);
    }

    /** A command line or script body is many lines; only NUL and half a surrogate cannot travel. */
    private static void requireScriptText(String value, String message) {
        if (value == null || value.isBlank() || value.length() > MAX_COMMAND_CHARS) {
            throw new IllegalArgumentException(message);
        }
        WireText.requireNoNul(value, message);
        WireText.requireWellFormed(value, message);
    }

    private static void requireOptionalScriptText(String value) {
        if (value != null) {
            if (value.length() > MAX_COMMAND_CHARS) {
                throw new IllegalArgumentException("command is too long");
            }
            WireText.requireNoNul(value, "command");
            WireText.requireWellFormed(value, "command");
        }
    }

    private static void requireOptional(String value, int max, String field) {
        if (value != null) {
            if (value.length() > max) {
                throw new IllegalArgumentException(field + " is too long");
            }
            WireText.requireNoControl(value, field);
        }
    }
}
