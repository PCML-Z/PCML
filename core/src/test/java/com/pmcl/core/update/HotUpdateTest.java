package com.pmcl.core.update;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotUpdateTest {
    private static final HotUpdateManifest.Host MAC = new HotUpdateManifest.Host("macos", "aarch64");

    @Test
    void canonicalPayloadListsFilesInPathOrder() {
        HotUpdateManifest manifest = HotUpdateManifest.verified("1.2.3", "", "sig", List.of(
                entry("app/b.dat", "bb", 2),
                entry("app/a.dat", "aa", 2)
        ));
        String canonical = manifest.canonical();
        assertTrue(canonical.startsWith("PMCL-HOTUPDATE-V1\n1.2.3\n"));
        assertTrue(canonical.indexOf("app/a.dat") < canonical.indexOf("app/b.dat"));
        assertTrue(canonical.contains("app/a.dat\taa\t2\thttps://example.com/a.dat\t\t\n"));
    }

    @Test
    void mandatoryFlagIsNotPartOfSignedPayload() {
        // 强制更新标记必须留在签名载荷之外：2.7 及更早客户端用同一规范串验签，
        // 一旦把它算进去，旧客户端会验签失败、连本次更新都装不上。
        List<HotUpdateManifest.FileEntry> files = List.of(
                entry("app/a.dat", "aa", 2),
                entry("app/b.dat", "bb", 2)
        );
        HotUpdateManifest optional = HotUpdateManifest.verified("2.7.1", "notes", "sig", files);
        HotUpdateManifest forced = HotUpdateManifest.verified("2.7.1", "notes", "sig", true, files);

        assertEquals(optional.canonical(), forced.canonical());
        assertFalse(optional.mandatory());
        assertTrue(forced.mandatory());
        assertTrue(forced.toJson().contains("\"mandatory\":true"));
        assertFalse(optional.toJson().contains("mandatory"));
    }

    @Test
    void unsignedOrUnsafeManifestIsRejected() {
        assertThrows(Exception.class, () -> HotUpdateManifest.parse("""
                {"version":"1.0.0","signature":"AAAA","files":[
                  {"path":"app/a.dat","sha256":"%s","size":1,"url":"https://example.com/a.dat"}
                ]}
                """.formatted("ab".repeat(32))));
        assertThrows(Exception.class, () -> HotUpdateManifest.parse("""
                {"version":"1.0.0","signature":"AAAA","files":[
                  {"path":"app/../../etc/passwd","sha256":"%s","size":1,"url":"https://example.com/a.dat"}
                ]}
                """.formatted("ab".repeat(32))));
        assertThrows(Exception.class, () -> HotUpdateManifest.parse("""
                {"version":"1.0.0","signature":"AAAA","files":[
                  {"path":"app/a.dat","sha256":"%s","size":1,"url":"http://example.com/a.dat"}
                ]}
                """.formatted("ab".repeat(32))));
    }

    @Test
    void planDownloadsOnlyChangedFiles(@TempDir Path root) throws Exception {
        Path app = root.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("keep.dat"), "same");
        Files.writeString(app.resolve("old.dat"), "old");
        HotUpdateManifest.FileEntry keep = file("app/keep.dat", Files.readAllBytes(app.resolve("keep.dat")));
        HotUpdateManifest.FileEntry changed = file("app/changed.dat", "new".getBytes(StandardCharsets.UTF_8));
        changed = new HotUpdateManifest.FileEntry(
                changed.path(), changed.sha256(), changed.size(), changed.url(), "windows", "x64");
        HotUpdateManifest.FileEntry missing = file("app/missing.dat", "miss".getBytes(StandardCharsets.UTF_8));
        HotUpdateManifest next = HotUpdateManifest.verified("2", "", "sig", List.of(keep, changed, missing));
        HotUpdateManifest previous = HotUpdateManifest.verified("1", "", "sig", List.of(
                file("app/old.dat", Files.readAllBytes(app.resolve("old.dat"))),
                keep
        ));
        HotUpdatePlanner.Plan plan = HotUpdatePlanner.plan(app, next, previous, MAC);
        assertEquals(List.of("app/missing.dat"), plan.downloads().stream().map(HotUpdateManifest.FileEntry::path).toList());
        assertEquals(List.of("app/old.dat"), plan.deletes());
        assertEquals(missing.size(), plan.downloadBytes());
    }

    @Test
    void startupCheckCatchesDamageAndCanRestoreBackup(@TempDir Path home) throws Exception {
        Path app = home.resolve("install").resolve("app");
        Files.createDirectories(app);
        Path file = app.resolve("ok.dat");
        Files.writeString(file, "good");
        assertEquals(AppResourceCheck.Status.OK, AppResourceCheck.check(home, app).status());
        assertEquals(AppResourceCheck.Status.OK, AppResourceCheck.check(home, app).status());

        Files.writeString(file, "bad!");
        AppResourceCheck.Report broken = AppResourceCheck.check(home, app);
        assertEquals(AppResourceCheck.Status.BROKEN, broken.status());
        assertTrue(broken.detail().contains("app/ok.dat"));

        Path backup = AppResourceCheck.backupFile(home, "app/ok.dat");
        Files.createDirectories(backup.getParent());
        Files.writeString(backup, "good");
        assertEquals(AppResourceCheck.Status.RESTORE, AppResourceCheck.check(home, app).status());
    }

    @Test
    void freshGithubInstallReplacesAStaleBaseline(@TempDir Path home) throws Exception {
        Path app = home.resolve("install").resolve("app");
        Files.createDirectories(app);
        writeJar(app.resolve("core-old.jar"));
        assertEquals(AppResourceCheck.Status.OK, AppResourceCheck.check(home, app, "2.10.0").status());

        Files.delete(app.resolve("core-old.jar"));
        Files.writeString(app.resolve("pmcl.cfg"), "app.classpath=$APPDIR/core-new.jar\n");
        writeJar(app.resolve("core-new.jar"));

        AppResourceCheck.Report replaced = AppResourceCheck.check(home, app, "2.11.1");
        assertEquals(AppResourceCheck.Status.OK, replaced.status());
        assertEquals(AppResourceCheck.Status.OK, AppResourceCheck.check(home, app, "2.11.1").status());
        assertTrue(Files.readString(AppResourceCheck.baselinePath(home)).contains("core-new.jar"));
    }

    @Test
    void sameFileNamesWithChangedBytesStayBroken(@TempDir Path home) throws Exception {
        Path app = home.resolve("app");
        Files.createDirectories(app);
        Path file = app.resolve("ok.dat");
        Files.writeString(file, "good");
        assertEquals(AppResourceCheck.Status.OK, AppResourceCheck.check(home, app, "2.11.1").status());

        Files.writeString(file, "bad!");
        AppResourceCheck.Report broken = AppResourceCheck.check(home, app, "2.11.1");
        assertEquals(AppResourceCheck.Status.BROKEN, broken.status());
        assertTrue(broken.detail().contains("app/ok.dat"));
    }

    @Test
    void tamperedInstalledManifestIsNotUsedForRepair(@TempDir Path home) throws Exception {
        Path app = home.resolve("app");
        Files.createDirectories(app);
        Files.writeString(app.resolve("ok.dat"), "good");
        Files.createDirectories(AppResourceCheck.installedManifest(home).getParent());
        Files.writeString(AppResourceCheck.installedManifest(home), "{");
        AppResourceCheck.Report report = AppResourceCheck.check(home, app);
        assertEquals(AppResourceCheck.Status.BROKEN, report.status());
        assertFalse(report.detail().isBlank());
    }

    @Test
    void corruptJarFailsEvenWhenTheDeclaredHashMatches(@TempDir Path app) throws Exception {
        Path jar = app.resolve("bad.jar");
        Files.writeString(jar, "not-a-jar");
        byte[] bytes = Files.readAllBytes(jar);
        HotUpdateManifest.FileEntry entry = file("app/bad.jar", bytes);
        List<String> broken = AppResourceCheck.mismatches(app, List.of(entry));
        assertEquals(List.of("app/bad.jar"), broken);

        Path good = app.resolve("good.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(good))) {
            zip.putNextEntry(new ZipEntry("a.txt"));
            zip.write("hi".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        HotUpdateManifest.FileEntry ok = file("app/good.jar", Files.readAllBytes(good));
        assertTrue(AppResourceCheck.mismatches(app, List.of(ok)).isEmpty());
    }

    @Test
    void repairStopsAfterOneAutomaticAttempt(@TempDir Path home) throws Exception {
        assertEquals(1, AppResourceCheck.RepairAttempts.next(home, "1.0"));
        assertEquals(2, AppResourceCheck.RepairAttempts.next(home, "1.0"));
        AppResourceCheck.RepairAttempts.clear(home);
        assertEquals(1, AppResourceCheck.RepairAttempts.next(home, "1.0"));
    }

    @Test
    void installScriptWaitsAndBacksUpBeforeCopy() throws Exception {
        String[] copy = {"/tmp/new.dat", "/Applications/PMCL.app/Contents/app/a.dat", "/tmp/backup/a.dat"};
        List<String[]> copies = java.util.Collections.singletonList(copy);
        String script = HotUpdateInstaller.renderUnix(42, true, copies, List.of(), "", "", "/Applications/PMCL.app/Contents/MacOS/pmcl", true);
        assertTrue(script.contains("kill -0 42"));
        assertTrue(script.contains("/Applications/PMCL.app/Contents/app/a.dat"));
        assertTrue(script.contains("/tmp/backup/a.dat"));
        assertEquals(1, script.split("osascript", -1).length - 1);
        assertTrue(script.indexOf("/tmp/backup/a.dat") < script.indexOf("osascript"));
        String direct = HotUpdateInstaller.renderUnix(7, false, copies, List.of(), "", "", "", false);
        assertFalse(direct.contains("/tmp/backup/a.dat"));
        assertFalse(direct.contains("osascript"));
        assertTrue(direct.contains("--reflink=auto"));
        String windows = HotUpdateInstaller.renderWindows(9, copies, List.of("/Applications/PMCL.app/Contents/app/old.dat"),
                "", "", "C:\\PMCL\\pmcl.exe", true);
        assertTrue(windows.contains("PID eq 9"));
        assertTrue(windows.contains("old.dat"));
        assertTrue(windows.contains("chcp 65001"));
    }

    @Test
    void installScriptAppliesStagedFiles(@TempDir Path root) throws Exception {
        applyTree(root.resolve("writable"), true, false);
        applyTree(root.resolve("linux-style"), false, false);
    }

    @Test
    void installScriptElevatesWhenTheAppDirectoryIsLocked(@TempDir Path root) throws Exception {
        applyTree(root.resolve("locked"), true, true);
    }

    @Test
    void elevatedInstallerScriptCompiles() throws Exception {
        if (!Files.isExecutable(Path.of("/usr/bin/osacompile"))) return;
        String script = HotUpdateInstaller.renderUnix(1, true, List.of(), List.of(), "", "", "", false);
        int start = script.indexOf("on run argv");
        int end = script.indexOf("\nAPPLESCRIPT\n");
        assertTrue(start > 0 && end > start, script);
        Path src = Files.createTempFile("pmcl-admin", ".applescript");
        Path out = Files.createTempFile("pmcl-admin", ".scpt");
        try {
            Files.writeString(src, script.substring(start, end) + "\n");
            Process proc = new ProcessBuilder("/usr/bin/osacompile", "-o", out.toString(), src.toString())
                    .redirectErrorStream(true)
                    .start();
            String err = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, proc.waitFor(), err);
        } finally {
            Files.deleteIfExists(src);
            Files.deleteIfExists(out);
        }
    }

    @Test
    void missingInstallDirectorySkipsTheCheck(@TempDir Path home) throws Exception {
        assertEquals(AppResourceCheck.Status.SKIPPED, AppResourceCheck.check(home, null).status());
    }

    @Test
    void changedFilesDownloadTogether(@TempDir Path root) throws Exception {
        byte[] first = "alpha-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] second = "beta-bytes!".getBytes(StandardCharsets.UTF_8);
        HotUpdateManifest.FileEntry a = file("app/a.dat", first);
        HotUpdateManifest.FileEntry b = file("app/b.dat", second);
        AtomicInteger inflight = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(2);
        HotUpdateDownloader.stage(root, List.of(a, b), null, null, (url, dest, progress) -> {
            int now = inflight.incrementAndGet();
            peak.accumulateAndGet(now, Math::max);
            started.countDown();
            try {
                assertTrue(started.await(2, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("等待并行下载时被打断", e);
            }
            Files.write(dest, url.endsWith("a.dat") ? first : second);
            progress.accept(Files.size(dest));
            inflight.decrementAndGet();
        });
        assertTrue(peak.get() >= 2);
        assertEquals("alpha-bytes", Files.readString(root.resolve("app/a.dat")));
        assertEquals("beta-bytes!", Files.readString(root.resolve("app/b.dat")));
    }

    @Test
    void unchangedEntrySkipsHashWhenSizeMatches(@TempDir Path root) throws Exception {
        Path app = root.resolve("app");
        Files.createDirectories(app);
        byte[] published = "same".getBytes(StandardCharsets.UTF_8);
        Files.write(app.resolve("keep.dat"), "XXXX".getBytes(StandardCharsets.UTF_8));
        HotUpdateManifest.FileEntry keep = file("app/keep.dat", published);
        HotUpdateManifest next = HotUpdateManifest.verified("2", "", "sig", List.of(keep));
        HotUpdateManifest previous = HotUpdateManifest.verified("1", "", "sig", List.of(keep));
        HotUpdatePlanner.Plan plan = HotUpdatePlanner.plan(app, next, previous, MAC);
        assertTrue(plan.downloads().isEmpty());

        Files.writeString(app.resolve("keep.dat"), "no");
        HotUpdatePlanner.Plan shortFile = HotUpdatePlanner.plan(app, next, previous, MAC);
        assertEquals(List.of("app/keep.dat"), shortFile.downloads().stream().map(HotUpdateManifest.FileEntry::path).toList());
    }

    @Test
    void changedHashStillDownloadsSameSizeFile(@TempDir Path root) throws Exception {
        Path app = root.resolve("app");
        Files.createDirectories(app);
        byte[] local = "XXXX".getBytes(StandardCharsets.UTF_8);
        Files.write(app.resolve("keep.dat"), local);
        HotUpdateManifest.FileEntry nextFile = file("app/keep.dat", "same".getBytes(StandardCharsets.UTF_8));
        HotUpdateManifest.FileEntry previousFile = file("app/keep.dat", local);
        HotUpdateManifest next = HotUpdateManifest.verified("2", "", "sig", List.of(nextFile));
        HotUpdateManifest previous = HotUpdateManifest.verified("1", "", "sig", List.of(previousFile));
        HotUpdatePlanner.Plan plan = HotUpdatePlanner.plan(app, next, previous, MAC);
        assertEquals(List.of("app/keep.dat"), plan.downloads().stream().map(HotUpdateManifest.FileEntry::path).toList());
    }

    @Test
    void stagedFileIsNotDownloadedAgain(@TempDir Path root) throws Exception {
        byte[] bytes = "alpha-bytes".getBytes(StandardCharsets.UTF_8);
        HotUpdateManifest.FileEntry entry = file("app/a.dat", bytes);
        Path dest = root.resolve("app/a.dat");
        Files.createDirectories(dest.getParent());
        Files.write(dest, bytes);
        AtomicInteger calls = new AtomicInteger();
        HotUpdateDownloader.stage(root, List.of(entry), null, null, (url, file, progress) -> {
            calls.incrementAndGet();
            throw new IOException("不应再次下载");
        });
        assertEquals(0, calls.get());
        assertEquals("alpha-bytes", Files.readString(dest));
    }

    @Test
    void badDownloadIsDeleted(@TempDir Path root) throws Exception {
        byte[] good = "good-bytes".getBytes(StandardCharsets.UTF_8);
        HotUpdateManifest.FileEntry entry = file("app/a.dat", good);
        IOException error = assertThrows(IOException.class, () ->
                HotUpdateDownloader.stage(root, List.of(entry), null, null, (url, dest, progress) ->
                        Files.writeString(dest, "tampered!!")));
        assertTrue(error.getMessage().contains("校验失败"));
        assertFalse(Files.exists(root.resolve("app/a.dat")));
    }

    private static void applyTree(Path root, boolean mac, boolean lockApp) throws Exception {
        Path app = root.resolve("My PMCL.app").resolve("Contents").resolve("app");
        Path staging = root.resolve("staging");
        Path backup = root.resolve("backup").resolve("app").resolve("sub").resolve("keep.dat");
        Files.createDirectories(app.resolve("sub"));
        Files.createDirectories(staging.resolve("app").resolve("sub"));
        Path live = app.resolve("sub").resolve("keep.dat");
        Path staged = staging.resolve("app").resolve("sub").resolve("keep.dat");
        Path old = app.resolve("gone.dat");
        Files.writeString(live, "old-bytes");
        Files.writeString(old, "remove-me");
        Files.writeString(staged, "new-bytes");
        Path manifestSrc = root.resolve("manifest.json");
        Path manifestDest = root.resolve("updates").resolve("installed-hotupdate.json");
        Files.writeString(manifestSrc, "{\"version\":\"9\"}");
        Path restarted = root.resolve("restarted");
        Path relaunch = root.resolve("relaunch.sh");
        Files.writeString(relaunch, "#!/bin/sh\n/usr/bin/touch '"
                + restarted.toString().replace("'", "'\"'\"'") + "'\n");
        relaunch.toFile().setExecutable(true);
        Process dead = new ProcessBuilder("/usr/bin/true").start();
        dead.waitFor();
        String script = HotUpdateInstaller.renderUnix(
                dead.pid(), mac,
                java.util.Collections.singletonList(new String[] {
                        staged.toString(), live.toString(), backup.toString()
                }),
                List.of(old.toString()),
                manifestSrc.toString(), manifestDest.toString(),
                relaunch.toString(), true);
        Path stub = Path.of("/tmp", "pmcl-osa-stub-" + ProcessHandle.current().pid() + "-" + root.getFileName());
        if (mac) {
            String stubBody = lockApp
                    ? "#!/bin/sh\n/bin/chmod -R u+w \"$PMCL_TEST_UNLOCK\"\n/bin/sh \"$2\" \"$3\" \"$4\" \"$5\"\n"
                    : "#!/bin/sh\necho elevated >&2\nexit 1\n";
            Files.writeString(stub, stubBody);
            stub.toFile().setExecutable(true);
            script = script.replace("/usr/bin/osascript", stub.toString());
        }
        Path scriptFile = root.resolve("apply.sh");
        Path log = root.resolve("apply.log");
        Files.writeString(scriptFile, script);
        boolean locked = false;
        try {
            if (lockApp) {
                var readOnly = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE);
                Files.setPosixFilePermissions(app.resolve("sub"), readOnly);
                Files.setPosixFilePermissions(app, readOnly);
                locked = true;
            }
            ProcessBuilder pb = new ProcessBuilder("/bin/sh", scriptFile.toString());
            pb.redirectErrorStream(true);
            pb.redirectOutput(log.toFile());
            if (lockApp) pb.environment().put("PMCL_TEST_UNLOCK", app.toString());
            Process proc = pb.start();
            boolean finished = proc.waitFor(15, TimeUnit.SECONDS);
            String output = Files.exists(log) ? Files.readString(log) : "";
            if (!finished) {
                proc.destroyForcibly();
                throw new AssertionError("安装脚本没有结束\n" + output + "\n" + script);
            }
            assertEquals(0, proc.exitValue(), output + "\n" + script);
            assertEquals("new-bytes", Files.readString(live));
            assertEquals("old-bytes", Files.readString(backup));
            assertFalse(Files.exists(old));
            assertEquals("{\"version\":\"9\"}", Files.readString(manifestDest));
            for (int i = 0; i < 50 && !Files.exists(restarted); i++) Thread.sleep(20);
            assertTrue(Files.exists(restarted), output);
            if (mac && !lockApp) assertFalse(output.contains("elevated"), output);
        } finally {
            if (locked) {
                var writable = EnumSet.allOf(PosixFilePermission.class);
                Files.setPosixFilePermissions(app, writable);
                Files.setPosixFilePermissions(app.resolve("sub"), writable);
            }
            Files.deleteIfExists(stub);
        }
    }

    private static void writeJar(Path jar) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("a.txt"));
            zip.write("hi".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    private static HotUpdateManifest.FileEntry entry(String path, String sha, long size) {
        return new HotUpdateManifest.FileEntry(path, sha, size, "https://example.com/" + path.substring(4), "", "");
    }

    private static HotUpdateManifest.FileEntry file(String path, byte[] bytes) throws Exception {
        return new HotUpdateManifest.FileEntry(path, sha256(bytes), bytes.length,
                "https://example.com/" + path.substring("app/".length()), "", "");
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
}
