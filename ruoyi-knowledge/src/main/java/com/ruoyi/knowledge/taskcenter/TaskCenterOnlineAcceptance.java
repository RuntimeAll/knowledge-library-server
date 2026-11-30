package com.ruoyi.knowledge.taskcenter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;

/** Operator-owned exact allowlist for the dedicated online acceptance account. */
final class TaskCenterOnlineAcceptance {
    static final String OWNER = "admin-test";
    private static final int MAX_BYTES = 8192;
    private static final int MAX_PAIRS = 64;
    private final String ownerId;
    private final String runId;
    private final Path allowlist;

    TaskCenterOnlineAcceptance(String ownerId, String runId, String allowlist) {
        this.ownerId = ownerId;
        this.runId = runId;
        if (ownerId.isBlank() && runId.isBlank() && allowlist.isBlank()) {
            this.allowlist = null;
            return;
        }
        check(ownerId.matches("[1-9][0-9]{0,18}") && runId.matches("[A-Za-z0-9_-]{1,64}")
                && !allowlist.isBlank(), "线上验收账号、批次和任务清单须同时配置", 400);
        this.allowlist = Path.of(allowlist);
        check(this.allowlist.isAbsolute(), "线上验收清单须使用绝对路径", 400);
    }

    static boolean uuid(String value) {
        return value != null && value.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    }

    String approvedRun(String taskId, String submissionId) {
        if (allowlist == null || !uuid(taskId) || !uuid(submissionId)) { return null; }
        try (var input = Files.newInputStream(allowlist)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) { return null; }
            var lines = new String(bytes, StandardCharsets.US_ASCII).lines().toList();
            if (lines.isEmpty() || !("runId=" + runId).equals(lines.get(0)) || lines.size() > MAX_PAIRS + 1) { return null; }
            Set<String> pairs = new HashSet<>();
            for (String line : lines.subList(1, lines.size())) {
                var pair = line.split("/", -1);
                if (pair.length != 2 || !uuid(pair[0]) || !uuid(pair[1]) || !pairs.add(line)) { return null; }
            }
            return pairs.contains(taskId + "/" + submissionId) ? runId : null;
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    boolean owns(TaskCenterRows.Work work) {
        return work != null && OWNER.equals(work.ownerUsername) && ownerId.equals(work.ownerUserId);
    }
}
