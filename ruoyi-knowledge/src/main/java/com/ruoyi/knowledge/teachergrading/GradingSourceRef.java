package com.ruoyi.knowledge.teachergrading;

import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Edit;
import java.util.regex.Pattern;

/** Only an authenticated, confirmed task can receive the reserved source prefix. */
record GradingSourceRef(String taskId, String resultId, Integer resultVersion, String hash) {
    private static final String PREFIX = "tc:";
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9._-]{1,64}");
    private static final Pattern HASH = Pattern.compile("[a-f0-9]{64}");

    static String resolve(Edit edit, boolean initial) {
        String manual = GradingRules.text(edit.sourceRef(), 160, "原批次号");
        if (manual != null && manual.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            throw GradingRules.invalid("工作台批次请从本人已确认的批改结果中选择");
        }
        if (edit.sourceTaskId() == null && edit.sourceResultId() == null
                && edit.sourceResultVersion() == null && edit.sourceManifestHash() == null) {
            return manual;
        }
        if (!initial || manual != null || !matches(edit.sourceTaskId(), ID) || !matches(edit.sourceResultId(), ID)
                || edit.sourceResultVersion() == null || edit.sourceResultVersion() < 1
                || !matches(edit.sourceManifestHash(), HASH)) {
            throw GradingRules.invalid("请核对工作台任务、批改结果、版本和清单摘要，不能同时手填批次号");
        }
        return GradingRules.text(PREFIX + edit.sourceTaskId() + ":" + edit.sourceResultId() + ":"
                + edit.sourceResultVersion() + ":" + edit.sourceManifestHash(), 160, "工作台来源");
    }

    private static boolean matches(String value, Pattern format) {
        return value != null && format.matcher(value).matches();
    }

    static GradingSourceRef parse(String reference) {
        if (reference == null || !reference.startsWith(PREFIX)) {
            return new GradingSourceRef(null, null, null, null);
        }
        String[] fields = reference.split(":", -1);
        if (fields.length != 5 || !matches(fields[1], ID) || !matches(fields[2], ID)
                || !fields[3].matches("[1-9][0-9]{0,9}") || Long.parseLong(fields[3]) > Integer.MAX_VALUE
                || !matches(fields[4], HASH)) {
            return new GradingSourceRef(null, null, null, null);
        }
        return new GradingSourceRef(fields[1], fields[2], Integer.valueOf(fields[3]), fields[4]);
    }
}
