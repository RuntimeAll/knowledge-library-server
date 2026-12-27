package com.ruoyi.knowledge.teachergrading;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.layout.KbLayoutProtocol;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Answer;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Edit;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class GradingRules {
    private static final Set<String> SUBJECTS = Set.of("MATH", "SCIENCE", "CHINESE", "ENGLISH");
    private static final Set<String> ACTIONS = Set.of("INITIAL", "CORRECTION", "REGRADE");
    private static final Set<String> JUDGEMENTS = Set.of("CORRECT", "WRONG", "PARTIAL", "PENDING");
    private static final BigDecimal MAX_SCORE = new BigDecimal("9999.99");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss");

    private GradingRules() {
    }

    record Position(String key, String unit) {
    }

    static Edit normalize(Edit edit) {
        if (edit == null || edit.items() == null || edit.items().isEmpty() || edit.items().size() > 200) {
            throw invalid("每次请提交1至200个评分位置");
        }
        String action = required(edit.action(), 16, "操作");
        boolean initial = "INITIAL".equals(action);
        if (!ACTIONS.contains(action) || initial != (edit.id() == null && edit.expectedVersion() == null)) {
            throw invalid("批改操作与目标版本不符");
        }
        if (!initial && (edit.expectedVersion() == null || edit.expectedVersion() < 1 || edit.id() == null)) {
            throw invalid("请指定批改单及当前版本");
        }
        String subject = text(edit.subject(), 40, "学科");
        if ((initial && subject == null) || (subject != null && !SUBJECTS.contains(subject))) {
            throw invalid("学科无效");
        }
        String title = initial ? required(edit.title(), 120, "标题") : text(edit.title(), 120, "标题");
        String source = GradingSourceRef.resolve(edit, initial);
        Integer structure = edit.materialStructureVersion();
        if ((edit.materialId() == null) != (structure == null) || (structure != null && structure < 1)) {
            throw invalid("试卷和结构版本须成对提供");
        }
        String submitted = "REGRADE".equals(action) && edit.submittedAt() == null ? null : time(edit.submittedAt());
        return new Edit(required(edit.eventKey(), 96, "请求标识"), id(edit.studentId()), action,
                initial ? null : id(edit.id()), edit.expectedVersion(), title, subject, submitted, source,
                optionalId(edit.materialId()), structure, edit.sourceTaskId(), edit.sourceResultId(),
                edit.sourceResultVersion(), edit.sourceManifestHash(), answers(edit.items(), initial));
    }

    static String fingerprint(Edit edit) {
        // A second transport key for a user-confirmed source must resolve to the same normalized payload.
        return KbLayoutProtocol.hash(new Edit(null, edit.studentId(), edit.action(), edit.id(), edit.expectedVersion(),
                edit.title(), edit.subject(), edit.submittedAt(), edit.sourceRef(), edit.materialId(),
                edit.materialStructureVersion(), edit.sourceTaskId(), edit.sourceResultId(), edit.sourceResultVersion(),
                edit.sourceManifestHash(), edit.items()));
    }

    private static List<Answer> answers(List<Answer> answers, boolean initial) {
        var result = new ArrayList<Answer>();
        var positions = new HashSet<Position>();
        var references = new HashMap<String, String>();
        for (Answer row : answers) {
            if (row == null || initial != (row.targetId() == null)) {
                throw invalid("请核对评分位置和原答编号");
            }
            String position = required(row.positionKey(), 96, "题位");
            String unit = text(row.unitKey(), 96, "小问");
            String question = optionalId(row.questionId());
            String version = row.questionRowVersion();
            if ((question == null) != (version == null)) {
                throw invalid("公共题号和题目版本须成对提供");
            }
            if (version != null && !"0".equals(version)) {
                id(version);
            }
            if (!positions.add(new Position(position, unit))) {
                throw invalid("同一题位和小问不能重复计分");
            }
            String scope = (unit == null ? "WHOLE" : "PART") + ":" + question + ":" + version;
            String existing = references.putIfAbsent(position, scope);
            if (existing != null && !existing.equals(scope)) {
                throw invalid("同一题位请统一题版和评分范围");
            }
            String judgement = required(row.judgement(), 12, "判定");
            BigDecimal earned = score(row.earnedScore());
            BigDecimal max = score(row.maxScore());
            checkScore(judgement, earned, max);
            result.add(new Answer(optionalId(row.targetId()), position, unit, question, version,
                    text(row.answer(), 2000, "作答"), values(row.selectedOptions(), 20, "选项"),
                    judgement, earned, max, values(row.errorReasons(), 10, "错因")));
        }
        return List.copyOf(result);
    }

    private static List<String> values(List<String> raw, int limit, String label) {
        if (raw == null) {
            return List.of();
        }
        if (raw.size() > 200) {
            throw invalid(label + "数量过多");
        }
        List<String> values = raw.stream().map(value -> required(value, 64, label)).distinct().toList();
        if (values.size() > limit) {
            throw invalid(label + "最多" + limit + "个");
        }
        return values;
    }

    private static void checkScore(String judgement, BigDecimal earned, BigDecimal max) {
        if (!JUDGEMENTS.contains(judgement) || (earned == null) != (max == null)) {
            throw invalid("请核对判定，同时填写得分与满分或同时留空");
        }
        if (earned == null) {
            return;
        }
        int compare = earned.compareTo(max);
        boolean consistent = switch (judgement) {
            case "CORRECT" -> compare == 0;
            case "WRONG" -> earned.signum() == 0;
            case "PARTIAL" -> earned.signum() > 0 && compare < 0;
            default -> false;
        };
        if (max.signum() <= 0 || !consistent) {
            throw invalid("判定与分数不符，待核请留空分数");
        }
    }

    private static BigDecimal score(BigDecimal raw) {
        if (raw == null) {
            return null;
        }
        if (raw.signum() < 0 || raw.compareTo(MAX_SCORE) > 0 || raw.stripTrailingZeros().scale() > 2) {
            throw invalid("分数应在0至9999.99之间，最多两位小数");
        }
        return raw.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static String optionalId(String raw) {
        return raw == null ? null : id(raw);
    }

    private static String id(String raw) {
        try {
            if (raw != null && raw.matches("[1-9][0-9]{0,18}")) {
                return Long.toString(Long.parseLong(raw));
            }
        } catch (NumberFormatException overflow) {
            throw invalid("编号超过有效范围");
        }
        throw invalid("编号或版本无效");
    }

    private static String time(String raw) {
        String value = required(raw, 19, "作答时间");
        try {
            LocalDateTime parsed = LocalDateTime.parse(value);
            if (parsed.getYear() < 1000 || (value.length() != 16 && value.length() != 19)) {
                throw invalid("请核对作答时间");
            }
            return TIME.format(parsed);
        } catch (DateTimeParseException failure) {
            throw invalid("作答时间应为年月日和时分，可含秒");
        }
    }

    static String text(String raw, int max, String field) {
        String value = raw == null ? null : raw.strip();
        if (value == null || value.isEmpty()) {
            return null;
        }
        if (value.length() > max || value.indexOf(0) >= 0) {
            throw invalid(field + "格式有误或超过" + max + "个字符");
        }
        return value;
    }

    private static String required(String raw, int max, String field) {
        String value = text(raw, max, field);
        if (value == null) {
            throw invalid("请填写" + field);
        }
        return value;
    }

    static ServiceException invalid(String message) {
        return new ServiceException(message, 400);
    }

    static ServiceException conflict() {
        return new ServiceException("批改版本已变化，请刷新后重试", 409);
    }

    static ServiceException absent() {
        return new ServiceException("批改记录不存在", 404);
    }
}
