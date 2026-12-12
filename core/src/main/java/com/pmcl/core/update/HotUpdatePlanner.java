package com.pmcl.core.update;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 对照本地 app 目录，算出要下载的文件和要从旧清单里删掉的文件。 */
public final class HotUpdatePlanner {
    private HotUpdatePlanner() {}

    public static final class Plan {
        private final List<HotUpdateManifest.FileEntry> downloads;
        private final List<String> deletes;

        Plan(List<HotUpdateManifest.FileEntry> downloads, List<String> deletes) {
            this.downloads = List.copyOf(downloads);
            this.deletes = List.copyOf(deletes);
        }

        public List<HotUpdateManifest.FileEntry> downloads() { return downloads; }
        public List<String> deletes() { return deletes; }

        public long downloadBytes() {
            long n = 0;
            for (HotUpdateManifest.FileEntry file : downloads) n += Math.max(0, file.size());
            return n;
        }

        public boolean isEmpty() {
            return downloads.isEmpty() && deletes.isEmpty();
        }
    }

    public static Plan plan(Path appDir, HotUpdateManifest next, HotUpdateManifest previous,
                            HotUpdateManifest.Host host) throws IOException {
        if (appDir == null || !Files.isDirectory(appDir)) {
            throw new IOException("找不到安装目录里的 app");
        }
        List<HotUpdateManifest.FileEntry> nextFiles = next.filesFor(host);
        Map<String, HotUpdateManifest.FileEntry> previousByPath = new HashMap<>();
        if (previous != null) {
            for (HotUpdateManifest.FileEntry old : previous.filesFor(host)) {
                previousByPath.putIfAbsent(old.path(), old);
            }
        }
        boolean[] download = new boolean[nextFiles.size()];
        List<Integer> hashIndexes = new ArrayList<>();
        for (int i = 0; i < nextFiles.size(); i++) {
            HotUpdateManifest.FileEntry file = nextFiles.get(i);
            Path dest = AppResourceCheck.resolve(appDir, file.path());
            if (trustedUnchanged(dest, file, previousByPath.get(file.path()))) continue;
            if (!presentWithSize(dest, file.size())) {
                download[i] = true;
                continue;
            }
            hashIndexes.add(i);
        }
        if (!hashIndexes.isEmpty()) {
            UpdateWorkers.parallel(hashIndexes.size(), "pmcl-hotupdate-hash", index -> {
                int fileIndex = hashIndexes.get(index);
                HotUpdateManifest.FileEntry file = nextFiles.get(fileIndex);
                Path dest = AppResourceCheck.resolve(appDir, file.path());
                if (!sameFile(dest, file)) download[fileIndex] = true;
            });
        }
        List<HotUpdateManifest.FileEntry> downloads = new ArrayList<>();
        Set<String> nextPaths = new LinkedHashSet<>();
        for (int i = 0; i < nextFiles.size(); i++) {
            HotUpdateManifest.FileEntry file = nextFiles.get(i);
            nextPaths.add(file.path());
            if (download[i]) downloads.add(file);
        }
        List<String> deletes = new ArrayList<>();
        if (previous != null) {
            for (HotUpdateManifest.FileEntry old : previous.filesFor(host)) {
                if (!nextPaths.contains(old.path())) deletes.add(old.path());
            }
        }
        return new Plan(downloads, deletes);
    }

    /**
     * 上一份已安装清单和新清单对这个文件的哈希、大小一致，本地文件大小也对得上。
     * 内容没变，不必再读一遍。大小相同但内容被换掉的情况仍由每次打开时的完整性检查处理。
     */
    private static boolean trustedUnchanged(Path dest, HotUpdateManifest.FileEntry file,
                                            HotUpdateManifest.FileEntry previous) throws IOException {
        if (previous == null || previous.size() != file.size() || !previous.sha256().equals(file.sha256())) {
            return false;
        }
        return presentWithSize(dest, file.size());
    }

    private static boolean presentWithSize(Path dest, long size) throws IOException {
        return Files.isRegularFile(dest) && !Files.isSymbolicLink(dest) && Files.size(dest) == size;
    }

    private static boolean sameFile(Path dest, HotUpdateManifest.FileEntry file) throws IOException {
        if (!Files.isRegularFile(dest) || Files.isSymbolicLink(dest)) return false;
        if (Files.size(dest) != file.size()) return false;
        if (!FileDigest.sha256(dest).equals(file.sha256())) return false;
        return FileDigest.contentLooksValid(dest);
    }
}
