package local.u39.containers;

import java.io.File;
import java.io.IOException;

/**
 * 2.4 Unified per-instance path & resource context.
 * Single source of truth for disk, snapshot, undo, recovery state, Compose projects, and rootfs paths.
 * Backward compatible: "default" maps directly to legacy files/data.img and files/projects.
 * Non-default instances never fall back to root files/data.img.
 */
final class InstanceContext {
    final String instanceId;
    final String displayName;
    final boolean isDefault;
    final File homeDir;
    final File instanceDir;
    final File diskPath;
    final File undoDiskPath;
    final File snapshotPath;
    final File partialDiskPath;
    final File expandTmpPath;
    final File projectDirectory;
    final File projectsUndoDir;
    final File recoveryStateFile;
    final String distroId;
    final File rootfsPath;
    final int cpus;
    final int memMb;
    final int webPort;

    private InstanceContext(File homeDir, InstanceStore.InstanceSpec spec, File rootfsPath) {
        this.homeDir = homeDir;
        this.instanceId = spec.id;
        this.displayName = spec.name;
        this.isDefault = spec.isDefault();
        this.instanceDir = this.isDefault ? homeDir : new File(new File(homeDir, "instances"), spec.id);
        this.diskPath = new File(this.instanceDir, "data.img");
        this.undoDiskPath = new File(this.instanceDir, "data.img.undo");
        this.snapshotPath = new File(this.instanceDir, "data.img.snapshot");
        this.partialDiskPath = new File(this.instanceDir, "data.img.partial");
        this.expandTmpPath = new File(this.instanceDir, "data.img.expand.tmp");
        this.projectDirectory = new File(this.instanceDir, "projects");
        this.projectsUndoDir = new File(this.instanceDir, "projects.undo");
        this.recoveryStateFile = new File(this.instanceDir, RecoveryManager.STATE_FILE);
        this.distroId = spec.distroId;
        this.rootfsPath = rootfsPath;
        this.cpus = spec.cpus;
        this.memMb = spec.memMb;
        this.webPort = spec.webPort;
    }

    static InstanceContext forSpec(File homeDir, InstanceStore.InstanceSpec spec) {
        if (spec == null) {
            spec = new InstanceStore.InstanceSpec(
                    InstanceStore.DEFAULT_ID, "默认实例", DistroStore.BUILTIN_ALPINE_ID,
                    2, 512, InstanceStore.DEFAULT_WEB_PORT, 0L);
        }
        File rootfs = new DistroStore(homeDir).resolveRootfsFile(spec.distroId);
        return new InstanceContext(homeDir, spec, rootfs);
    }

    static InstanceContext resolveActive(File homeDir, int defaultCpus, int defaultMemMb) {
        InstanceStore store = new InstanceStore(homeDir);
        try {
            InstanceStore.InstanceSpec spec = store.activeInstance(defaultCpus, defaultMemMb);
            if (spec.isDefault()) {
                spec = new InstanceStore.InstanceSpec(
                        spec.id, spec.name, spec.distroId,
                        GuestFiles.sanitizeCpus(defaultCpus),
                        GuestFiles.sanitizeMemMb(defaultMemMb),
                        spec.webPort, spec.createdAtMs);
            }
            return forSpec(homeDir, spec);
        } catch (IOException e) {
            InstanceStore.InstanceSpec fallback = new InstanceStore.InstanceSpec(
                    InstanceStore.DEFAULT_ID, "默认实例", DistroStore.BUILTIN_ALPINE_ID,
                    defaultCpus, defaultMemMb, InstanceStore.DEFAULT_WEB_PORT, 0L);
            return forSpec(homeDir, fallback);
        }
    }
}
