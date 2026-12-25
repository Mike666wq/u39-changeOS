package local.u39.containers;

/**
 * v8.0.0 Unified Cluster Execution Dispatcher.
 * - Remote LAN Linux nodes run directly through NativeSshManager (no UML VM dependency!).
 * - Local UML node continues running through PtyClient.exec.
 * Zero Android dependencies so it runs directly inside host JVM unit tests.
 */
final class ClusterExec {
    private ClusterExec() { }

    static boolean isTargetReady(Arm64BuildWorkflow.BuildNode target, boolean umlReady) {
        return ClusterContext.isRemote(target) || umlReady;
    }

    static PtyClient.ExecResult exec(String umlToken,
                                     Arm64BuildWorkflow.BuildNode target,
                                     String rawCmd,
                                     int timeoutMs,
                                     PtyClient.LineConsumer onLine) {
        if (ClusterContext.isRemote(target)) {
            return NativeSshManager.shared().exec(target, rawCmd, timeoutMs, onLine);
        }
        return PtyClient.exec(umlToken, rawCmd, timeoutMs, onLine);
    }
}
