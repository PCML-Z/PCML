package com.pmcl.core.mods;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pmcl.core.util.FileUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模组标签持久化：将用户自定义标签（如「性能」「科技」「魔法」）保存到 {@code ~/.pmcl/mod_tags.json}。
 * <p>
 * 格式：{@code { "jarFileName": ["标签1", "标签2"], ... }}
 * <p>
 * 线程安全：所有方法 synchronized。
 */
public final class ModTagStore {

    private final Path dataFile;
    private final Gson gson = new Gson();
    private final Map<String, List<String>> tagMap = new LinkedHashMap<>();
    /** 标签文件解析失败后为 false，setTags 不能把空表写回去。 */
    private boolean writable = true;

    public ModTagStore(Path dataFile) {
        this.dataFile = dataFile;
        load();
    }

    /** 获取指定 jar 文件的标签列表（返回副本） */
    public synchronized List<String> getTags(String jarFile) {
        if (jarFile == null || jarFile.isEmpty()) return Collections.emptyList();
        List<String> tags = tagMap.get(jarFile);
        return tags != null ? new ArrayList<>(tags) : Collections.emptyList();
    }

    /** 设置指定 jar 文件的标签列表（覆盖） */
    public synchronized void setTags(String jarFile, List<String> tags) {
        if (!writable) {
            System.err.println("[ModTagStore] 标签文件无法解析，拒绝覆盖");
            return;
        }
        if (jarFile == null || jarFile.isEmpty()) return;
        if (tags == null || tags.isEmpty()) {
            tagMap.remove(jarFile);
            String base = fileNameOf(jarFile);
            if (base != null && !base.equals(jarFile)) tagMap.remove(base);
        } else {
            List<String> clean = new ArrayList<>();
            for (String t : tags) {
                String trimmed = t.trim();
                if (!trimmed.isEmpty() && !clean.contains(trimmed)) clean.add(trimmed);
            }
            tagMap.put(jarFile, clean);
            String base = fileNameOf(jarFile);
            if (base != null && !base.equals(jarFile)) tagMap.remove(base);
        }
        save();
    }

    private static String fileNameOf(String jarFile) {
        if (jarFile == null || jarFile.isEmpty()) return null;
        int slash = Math.max(jarFile.lastIndexOf('/'), jarFile.lastIndexOf('\\'));
        return slash >= 0 && slash < jarFile.length() - 1 ? jarFile.substring(slash + 1) : jarFile;
    }

    /** 获取所有已使用的标签（去重排序） */
    public synchronized List<String> getAllTags() {
        java.util.Set<String> all = new java.util.TreeSet<>();
        for (List<String> tags : tagMap.values()) {
            all.addAll(tags);
        }
        return new ArrayList<>(all);
    }

    /** 将标签应用到已扫描的模组列表（原地修改 ModMeta） */
    public synchronized void applyTags(List<ModMeta> mods) {
        if (mods == null) return;
        for (ModMeta mod : mods) {
            List<String> tags = getTags(mod.getJarPath());
            if (tags.isEmpty()) tags = getTags(mod.getJarFile());
            mod.setTags(tags);
        }
    }

    // ===== 持久化 =====

    private void load() {
        if (!Files.exists(dataFile)) return;
        try {
            String content = new String(Files.readAllBytes(dataFile), StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(content).getAsJsonObject();
            Map<String, List<String>> next = new LinkedHashMap<>();
            for (Map.Entry<String, com.google.gson.JsonElement> e : root.entrySet()) {
                String jar = e.getKey();
                List<String> tags = new ArrayList<>();
                if (e.getValue().isJsonArray()) {
                    for (com.google.gson.JsonElement elem : e.getValue().getAsJsonArray()) {
                        if (elem.isJsonPrimitive()) tags.add(elem.getAsString());
                    }
                }
                if (!tags.isEmpty()) next.put(jar, tags);
            }
            tagMap.clear();
            tagMap.putAll(next);
            writable = true;
        } catch (Throwable t) {
            writable = false;
            FileUtils.copyCorruptSibling(dataFile);
            System.err.println("[ModTagStore] 标签文件无法解析，已保留原文件: " + t.getMessage());
        }
    }

    private synchronized void save() {
        if (!writable) {
            System.err.println("[ModTagStore] 标签文件无法解析，拒绝覆盖");
            return;
        }
        try {
            Files.createDirectories(dataFile.getParent());
            JsonObject root = new JsonObject();
            for (Map.Entry<String, List<String>> e : tagMap.entrySet()) {
                com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
                for (String t : e.getValue()) arr.add(t);
                root.add(e.getKey(), arr);
            }
            Path tmp = dataFile.resolveSibling(dataFile.getFileName() + ".tmp");
            Files.write(tmp, gson.toJson(root).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, dataFile, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, dataFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            System.err.println("[ModTagStore] 保存失败: " + e.getMessage());
        }
    }
}
