package local.u39.containers;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Curated ARM64-compatible official Docker images plus optional Docker Hub search. */
final class OfficialCatalog {
    static final class Item {
        final String category, ref, desc;
        final boolean official;
        Item(String category, String ref, String desc, boolean official) {
            this.category = category;
            this.ref = ref;
            this.desc = desc;
            this.official = official;
        }
    }

    static final List<Item> ITEMS = Arrays.asList(
        new Item("基础与工具", "alpine:latest", "极简 Linux 基础镜像 (~7 MB)", true),
        new Item("基础与工具", "busybox:1.37.0", "轻量工具集与简易 HTTP 服务", true),
        new Item("基础与工具", "ubuntu:24.04", "Ubuntu 24.04 LTS 标准环境", true),
        new Item("基础与工具", "debian:bookworm-slim", "Debian 12 精简版", true),

        new Item("Web 与反代", "nginx:alpine", "高性能静态网站与反向代理", true),
        new Item("Web 与反代", "caddy:2-alpine", "自动 HTTPS 的现代 Web 服务器", true),
        new Item("Web 与反代", "traefik:v3.1", "云原生反向代理与路由", true),

        new Item("开发运行时", "python:3.12-alpine", "Python 3.12 精简运行环境", true),
        new Item("开发运行时", "node:20-alpine", "Node.js 20 LTS 精简环境", true),
        new Item("开发运行时", "golang:1.23-alpine", "Go 1.23 编译与运行环境", true),

        new Item("数据库与缓存", "redis:7-alpine", "内存键值数据库与缓存", true),
        new Item("数据库与缓存", "mariadb:11", "MariaDB 11 关系型数据库", true),
        new Item("数据库与缓存", "postgres:16-alpine", "PostgreSQL 16 数据库", true),

        new Item("常用自托管", "louislam/uptime-kuma:1", "服务可用性监控面板", false),
        new Item("常用自托管", "xhofe/alist:latest", "多存储网盘文件列表", false),
        new Item("常用自托管", "neosmemo/memos:stable", "轻量自托管笔记备忘", false)
    );

    static List<Item> searchDockerHub(String query) throws IOException {
        String encoded = URLEncoder.encode(query.trim(), "UTF-8");
        java.net.URL url = new java.net.URL("https://hub.docker.com/v2/search/repositories/?query=" + encoded + "&page_size=12");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("Accept", "application/json");
        int code = conn.getResponseCode();
        if (code != 200) throw new IOException("HTTP " + code);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        } finally {
            conn.disconnect();
        }
        List<Item> results = new ArrayList<>();
        try {
            org.json.JSONObject root = new org.json.JSONObject(sb.toString());
            org.json.JSONArray arr = root.optJSONArray("results");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject obj = arr.getJSONObject(i);
                    String name = obj.optString("repo_name", "").trim();
                    if (name.isEmpty()) continue;
                    String desc = obj.optString("short_description", "").trim();
                    boolean official = obj.optBoolean("is_official", false);
                    results.add(new Item("Hub 搜索结果", name + ":latest", desc.isEmpty() ? "Docker Hub 镜像" : desc, official));
                }
            }
        } catch (org.json.JSONException e) {
            throw new IOException("JSON parse failed", e);
        }
        return results;
    }
}
