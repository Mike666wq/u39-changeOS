package local.u39.containers;

import java.util.Locale;

/**
 * v6.7 ContainerRuntime abstraction unifying Docker and Podman CLI commands
 * (pure Java, zero Android dependencies).
 */
final class ContainerRuntime {
    enum Engine {
        DOCKER("docker", "Docker"),
        PODMAN("podman", "Podman");

        final String bin;
        final String label;

        Engine(String bin, String label) {
            this.bin = bin;
            this.label = label;
        }

        static Engine fromId(String raw) {
            if (raw != null && "podman".equalsIgnoreCase(raw.trim())) {
                return PODMAN;
            }
            return DOCKER;
        }
    }

    private static volatile Engine activeEngine = Engine.DOCKER;

    static Engine activeEngine() {
        return activeEngine;
    }

    static void setActiveEngine(Engine engine) {
        activeEngine = engine == null ? Engine.DOCKER : engine;
    }

    static ContainerRuntime active() {
        return new ContainerRuntime(activeEngine);
    }

    private final Engine engine;

    ContainerRuntime(Engine engine) {
        this.engine = engine == null ? Engine.DOCKER : engine;
    }

    Engine engine() {
        return engine;
    }

    String binary() {
        return engine.bin;
    }

    String displayName() {
        return engine.label;
    }

    String buildListContainersCommand(boolean all) {
        return engine.bin + " ps" + (all ? " -a" : "")
                + " --format '{{.ID}}\t{{.Names}}\t{{.Image}}\t{{.Status}}\t{{.State}}\t{{.Ports}}'";
    }

    String buildListImagesCommand() {
        return engine.bin + " images --format '{{.Repository}}:{{.Tag}}\t{{.ID}}\t{{.Size}}'";
    }

    String buildProbeVersionCommand() {
        return engine.bin + " --version 2>/dev/null || echo MISSING";
    }

    String buildLifecycleCommand(String action, String containerRef) {
        String safeAction = sanitizeAction(action);
        String safeRef = sanitizeRef(containerRef);
        return engine.bin + " " + safeAction + " " + DockerClient.shQuote(safeRef);
    }

    String buildLogsCommand(String containerRef, int tailLines) {
        int tail = Math.max(10, Math.min(500, tailLines));
        return engine.bin + " logs --tail " + tail + " " + DockerClient.shQuote(sanitizeRef(containerRef));
    }

    String buildExecShellCommand(String containerRef, String shell) {
        String sh = (shell == null || shell.trim().isEmpty()) ? "/bin/sh" : shell.trim();
        if (!"/bin/sh".equals(sh) && !"/bin/bash".equals(sh) && !"sh".equals(sh) && !"bash".equals(sh)) {
            sh = "/bin/sh";
        }
        return engine.bin + " exec -it " + DockerClient.shQuote(sanitizeRef(containerRef)) + " " + sh;
    }

    private static String sanitizeAction(String action) {
        String a = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        switch (a) {
            case "start":
            case "stop":
            case "restart":
            case "rm":
            case "pause":
            case "unpause":
                return a;
            default:
                throw new IllegalArgumentException("不支持的容器操作: " + action);
        }
    }

    private static String sanitizeRef(String ref) {
        if (ref == null) throw new IllegalArgumentException("容器标识不能为空");
        String r = ref.trim();
        if (r.isEmpty() || !r.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException("非法容器标识: " + ref);
        }
        return r;
    }
}
