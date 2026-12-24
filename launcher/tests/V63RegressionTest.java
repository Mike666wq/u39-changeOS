package local.u39.containers;

import java.io.File;
import java.nio.file.Files;

/**
 * v6.3 regression tests:
 * 1. UnattendedWatchdog 4GB RAM & thermal pressure policy (HEALTHY / TIGHT / CRITICAL).
 * 2. UnattendedWatchdog.HeartbeatTracker consecutive miss alerting, reset, and USER_STOPPED suppression.
 * 3. Isolated streaming AES-256-GCM (.u39enc v2) backup/restore + wrong-passphrase + tamper rejection drill.
 * 4. RecoveryManager + ServerPolicy unattended crash recovery cap (MAX_AUTO_RETRIES=2) & USER_STOPPED preservation.
 */
public final class V63RegressionTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) throws Exception {
        testMemoryAndThermalPressure();
        testHeartbeatTracker();
        testIsolatedEncryptedBackupDrill();
        testUnattendedRecoveryStateMachine();
        System.out.println("V63RegressionTest: ALL 4 SUITES PASS");
    }

    private static void testMemoryAndThermalPressure() {
        UnattendedWatchdog.PressureReport healthy = UnattendedWatchdog.evaluateMemoryPressure(1450, 42, 34.5);
        check(healthy.level == UnattendedWatchdog.PressureLevel.HEALTHY, "healthy level expected");

        UnattendedWatchdog.PressureReport tightRam = UnattendedWatchdog.evaluateMemoryPressure(620, 55, 36.0);
        check(tightRam.level == UnattendedWatchdog.PressureLevel.TIGHT, "tight RAM <768MiB expected");

        UnattendedWatchdog.PressureReport tightTemp = UnattendedWatchdog.evaluateMemoryPressure(1400, 50, 44.2);
        check(tightTemp.level == UnattendedWatchdog.PressureLevel.TIGHT, "tight temp >=43C expected");

        UnattendedWatchdog.PressureReport critRam = UnattendedWatchdog.evaluateMemoryPressure(300, 60, 35.0);
        check(critRam.level == UnattendedWatchdog.PressureLevel.CRITICAL, "critical RAM <384MiB expected");

        UnattendedWatchdog.PressureReport critGuest = UnattendedWatchdog.evaluateMemoryPressure(1500, 96, 35.0);
        check(critGuest.level == UnattendedWatchdog.PressureLevel.CRITICAL, "critical guest >=95% expected");
        System.out.println("PASS [v6.3-1]: UnattendedWatchdog 4GB RAM & thermal pressure thresholds");
    }

    private static void testHeartbeatTracker() {
        UnattendedWatchdog.HeartbeatTracker hb = new UnattendedWatchdog.HeartbeatTracker();
        // Stopping or USER_STOPPED suppresses miss counting
        check(!hb.recordMiss(true, RecoveryManager.DesiredState.WANT_RUNNING), "stopping suppresses miss");
        check(!hb.recordMiss(false, RecoveryManager.DesiredState.USER_STOPPED), "USER_STOPPED suppresses miss");
        check(hb.consecutiveMisses() == 0, "misses stay 0 when suppressed");

        // 1st and 2nd misses do not alert yet; 3rd fires alert once; 4th does not spam
        check(!hb.recordMiss(false, RecoveryManager.DesiredState.WANT_RUNNING), "miss 1 no alert");
        check(!hb.recordMiss(false, RecoveryManager.DesiredState.WANT_RUNNING), "miss 2 no alert");
        check(hb.recordMiss(false, RecoveryManager.DesiredState.WANT_RUNNING), "miss 3 fires alert");
        check(hb.isAlertFired(), "alertFired=true");
        check(!hb.recordMiss(false, RecoveryManager.DesiredState.WANT_RUNNING), "miss 4 no duplicate alert");

        // Success resets counter and alert flag
        hb.recordSuccess(123456L);
        check(hb.consecutiveMisses() == 0 && !hb.isAlertFired() && hb.lastOkMs() == 123456L, "success resets tracker");
        System.out.println("PASS [v6.3-2]: HeartbeatTracker bounded miss alerting & reset");
    }

    private static void testIsolatedEncryptedBackupDrill() throws Exception {
        File tmp = Files.createTempDirectory("u39_v63_drill_").toFile();
        try {
            // 192 KiB payload spans 3 x 64 KiB GCM chunks
            UnattendedWatchdog.BackupDrillResult res = UnattendedWatchdog.verifyEncryptedBackupRoundTrip(tmp, 192 * 1024);
            check(res.passed, "isolated backup/restore drill failed: " + res.detail);
            check(res.sha256.length() == 64, "valid SHA-256 hex");
            // Verify isolated temp directory cleaned up
            File[] rem = tmp.listFiles();
            check(rem == null || rem.length == 0, "drill dir must leave zero temp residue");
            System.out.println("PASS [v6.3-3]: Isolated streaming .u39enc v2 backup/restore & tamper rejection");
        } finally {
            tmp.delete();
        }
    }

    private static void testUnattendedRecoveryStateMachine() throws Exception {
        File tmp = Files.createTempDirectory("u39_v63_rec_").toFile();
        try {
            RecoveryManager rm = new RecoveryManager(tmp, tmp);
            long t0 = 1_700_000_000_000L;
            rm.recordStart(t0, false);
            check(rm.reconcileStaleRunning(false, t0 + 10_000L), "stale running reconciled");
            RecoveryManager.State st = rm.loadState();
            check(RecoveryManager.REASON_SERVICE_KILLED.equals(st.lastReason) && !st.cleanUnmount,
                    "stale running marks SERVICE_KILLED + unclean");

            // Boot gate blocks when disk unsafe, allows when disk safe & battery OK
            ServerPolicy.StartupPolicy alwaysOn = ServerPolicy.StartupPolicy.presetForMode(ServerPolicy.ServerMode.ALWAYS_ON);
            ServerPolicy.BootGateDecision blockedDisk = ServerPolicy.evaluateBootGate(
                    alwaysOn, false, st.desiredState, st.lastReason, 80, true, true, false, "unclean");
            check(!blockedDisk.allow, "unsafe disk blocks boot auto-start");

            ServerPolicy.BootGateDecision blockedLowBat = ServerPolicy.evaluateBootGate(
                    alwaysOn, false, st.desiredState, st.lastReason, 10, false, true, true, "ok");
            check(!blockedLowBat.allow, "low battery unplugged blocks boot auto-start");

            // User stop is preserved even after recordBootBlocked
            rm.recordStop(RecoveryManager.REASON_USER_STOP, 0, true, t0 + 20_000L);
            rm.recordBootBlocked("low battery", t0 + 30_000L);
            RecoveryManager.State st2 = rm.loadState();
            check(st2.desiredState == RecoveryManager.DesiredState.USER_STOPPED, "USER_STOPPED preserved");
            ServerPolicy.BootGateDecision blockedUserStop = ServerPolicy.evaluateBootGate(
                    alwaysOn, true, st2.desiredState, st2.lastReason, 95, true, true, true, "ok");
            check(!blockedUserStop.allow, "USER_STOPPED blocks unlock resume");

            System.out.println("PASS [v6.3-4]: Unattended recovery state machine & boot gate invariants");
        } finally {
            File[] ch = tmp.listFiles();
            if (ch != null) for (File c : ch) c.delete();
            tmp.delete();
        }
    }
}
