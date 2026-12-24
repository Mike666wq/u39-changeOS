package local.u39.containers;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v6.5 Isolated per-project Compose .env file store (pure Java, zero Android deps).
 * Stores project .env alongside compose projects in <instanceDir>/projects/<safeId>.env,
 * validates KEY=VALUE syntax, and masks sensitive keys for logs/diagnostics.
 */
final class ComposeEnvStore {
    private final File projectsDir;

    ComposeEnvStore(File instanceDir) {
        this.projectsDir = new File(instanceDir, "projects");
    }

    static String sanitizeProjectId(String projectId) {
        if (projectId == null || projectId.trim().isEmpty()) return "builtin";
        String clean = projectId.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        while (clean.contains("..")) clean = clean.replace("..", "_");
        return clean.isEmpty() ? "builtin" : clean;
    }

    File envFile(String projectId) {
        return new File(projectsDir, sanitizeProjectId(projectId) + ".env");
    }

    synchronized String read(String projectId) throws IOException {
        File f = envFile(projectId);
        if (!f.isFile()) return "";
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    synchronized boolean exists(String projectId) {
        File f = envFile(projectId);
        return f.isFile() && f.length() > 0;
    }

    /** Returns true if this instance's projects directory contains any non-empty .env file. */
    synchronized boolean hasAnyEnvFile() {
        return dirHasNonEmptyEnvFile(projectsDir);
    }

    /** Returns true if the default instance or any instance under home/instances contains a non-empty .env file. */
    static boolean hasAnyEnvFileInHome(File home) {
        if (home == null) return false;
        if (dirHasNonEmptyEnvFile(new File(home, "projects"))) return true;
        File instances = new File(home, "instances");
        File[] dirs = instances.listFiles();
        if (dirs != null) {
            for (File d : dirs) {
                if (d.isDirectory() && dirHasNonEmptyEnvFile(new File(d, "projects"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean dirHasNonEmptyEnvFile(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File[] files = dir.listFiles();
        if (files == null) return false;
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".env") && f.length() > 0) {
                return true;
            }
        }
        return false;
    }

    synchronized void save(String projectId, String content) throws IOException {
        String normalized = normalizeContent(content);
        if (normalized.isEmpty()) {
            delete(projectId);
            return;
        }
        List<String> errs = validateEnvContent(normalized);
        if (!errs.isEmpty()) {
            throw new IOException(errs.get(0));
        }
        if (!projectsDir.isDirectory() && !projectsDir.mkdirs()) {
            throw new IOException("无法创建项目目录：" + projectsDir.getName());
        }
        File target = envFile(projectId);
        File tmp = new File(projectsDir, target.getName() + ".tmp");
        Files.write(tmp.toPath(), normalized.getBytes(StandardCharsets.UTF_8));
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    synchronized boolean delete(String projectId) {
        File f = envFile(projectId);
        return !f.exists() || f.delete();
    }

    static String normalizeContent(String raw) {
        if (raw == null) return "";
        String norm = raw.replace("\r\n", "\n").replace('\r', '\n').trim();
        return norm.isEmpty() ? "" : (norm + "\n");
    }

    static List<String> validateEnvContent(String raw) {
        List<String> errors = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return errors;
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int eq = t.indexOf('=');
            if (eq <= 0) {
                errors.add("第 " + (i + 1) + " 行缺少 '='，格式需为 KEY=VALUE");
                continue;
            }
            String key = t.substring(0, eq).trim();
            if (!key.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                errors.add("第 " + (i + 1) + " 行变量名不合法：" + key);
            }
        }
        return errors;
    }

    static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        String u = key.trim().toUpperCase(Locale.US);
        return u.contains("TOKEN") || u.contains("SECRET") || u.contains("PASSWORD")
                || u.contains("PASS") || u.contains("KEY") || u.contains("AUTH")
                || u.contains("CREDENTIAL");
    }

    static String maskSensitiveEnv(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("#")) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String k = line.substring(0, eq).trim();
                    String v = line.substring(eq + 1);
                    if (isSensitiveKey(k) && !v.isEmpty()) {
                        String masked = v.length() <= 4 ? "***" : (v.substring(0, 3) + "***");
                        line = k + "=" + masked;
                    }
                }
            }
            sb.append(line);
            if (i + 1 < lines.length) sb.append('\n');
        }
        return sb.toString();
    }
}
