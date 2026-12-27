package com.ruoyi.knowledge.personalstudent;

import com.github.pagehelper.PageHelper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.mapper.PersonalStudentMapper;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Archive;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Edit;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Page;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Row;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Values;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.View;
import com.ruoyi.knowledge.service.impl.TextbookOptions;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PersonalStudentService {
    private static final ZoneId SCHOOL_ZONE = ZoneId.of("Asia/Shanghai");
    private static final MonthDay SCHOOL_YEAR_START = MonthDay.of(7, 1);
    private static final List<String> GRADES = List.of("一年级", "二年级", "三年级", "四年级", "五年级", "六年级",
            "七年级", "八年级", "九年级", "高一", "高二", "高三");
    private final PersonalStudentMapper mapper;

    public PersonalStudentService(PersonalStudentMapper mapper) {
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public Page list(int pageNum, int pageSize, String q, boolean archived) {
        if (pageNum < 1 || pageSize < 1 || pageSize > 100) {
            throw new ServiceException("页码从1开始，每页1至100条", 400);
        }
        String keyword = optionalField(q, 50, "关键词");
        if (keyword != null) {
            keyword = keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        }
        long owner = SecurityUtils.getUserId();
        var page = PageHelper.startPage(pageNum, pageSize).setReasonable(false);
        try {
            LocalDate today = LocalDate.now(SCHOOL_ZONE);
            List<View> students = mapper.list(owner, keyword, archived).stream().map(row -> view(row, today)).toList();
            return new Page(students, page.getTotal());
        } finally {
            PageHelper.clearPage();
        }
    }

    @Transactional(readOnly = true)
    public View get(long id) {
        return read(SecurityUtils.getUserId(), positive(id));
    }

    @Transactional
    public View create(Edit edit) {
        long owner = SecurityUtils.getUserId();
        Values student = values(edit, LocalDate.now(SCHOOL_ZONE));
        mapper.insert(owner, student);
        return read(owner, student.id);
    }

    @Transactional
    public View update(long id, Edit edit) {
        long owner = SecurityUtils.getUserId();
        positive(id);
        long version = version(edit == null ? null : edit.rowVersion());
        Values student = values(edit, LocalDate.now(SCHOOL_ZONE));
        checkVersion(require(mapper.lock(owner, id)), version);
        if (mapper.update(owner, id, version, student) != 1) {
            throw conflict();
        }
        return read(owner, id);
    }

    @Transactional
    public View archive(long id, Archive request) {
        long owner = SecurityUtils.getUserId();
        positive(id);
        if (request == null || request.archived() == null) {
            throw new ServiceException("请选择归档或恢复", 400);
        }
        long version = version(request.rowVersion());
        Row current = require(mapper.lock(owner, id));
        checkVersion(current, version);
        if (current.archived() == request.archived()) {
            return view(current, LocalDate.now(SCHOOL_ZONE));
        }
        if (mapper.archive(owner, id, version, request.archived()) != 1) {
            throw conflict();
        }
        return read(owner, id);
    }

    private View read(long owner, long id) {
        return view(require(mapper.find(owner, id)), LocalDate.now(SCHOOL_ZONE));
    }

    static View view(Row row, LocalDate date) {
        Integer currentGrade = row.gradeNo();
        if (currentGrade != null && row.gradeYear() != null) {
            currentGrade = Math.max(1, Math.min(12, currentGrade + schoolYear(date) - row.gradeYear()));
        }
        String gradeLabel = currentGrade == null ? null : GRADES.get(currentGrade - 1);
        return new View(Long.toString(row.id()), Long.toString(row.rowVersion()), row.name(), row.gradeNo(),
                row.gradeYear(), currentGrade, gradeLabel, row.subject(), row.textbookVersion(),
                row.parentPhoneMask(), row.parentPhone(), row.color(), row.archived(), row.createTime(), row.updateTime());
    }

    static int schoolYear(LocalDate date) {
        return MonthDay.from(date).isBefore(SCHOOL_YEAR_START) ? date.getYear() - 1 : date.getYear();
    }

    static Values values(Edit edit, LocalDate date) {
        if (edit == null) {
            throw new ServiceException("请填写学生信息", 400);
        }
        String name = optionalField(edit.name(), 50, "学生姓名");
        if (name == null) {
            throw new ServiceException("学生姓名不能为空", 400);
        }
        Integer grade = edit.gradeNo();
        Integer year = edit.gradeYear();
        if (grade != null && (grade < 1 || grade > 12)) {
            throw new ServiceException("年级须为1至12", 400);
        }
        if (grade == null && year != null) {
            throw new ServiceException("设定学年前请先选择年级", 400);
        }
        if (grade != null && year == null) {
            year = schoolYear(date);
        }
        if (year != null && (year < 1900 || year > schoolYear(date) + 1)) {
            throw new ServiceException("学年起始年份无效", 400);
        }
        String phone = optionalField(edit.parentPhone(), 20, "家长电话");
        if (phone != null && (!phone.matches("[+0-9 ()-]+") || phone.replaceAll("[^0-9]", "").length() < 5)) {
            throw new ServiceException("请填写有效的家长电话", 400);
        }
        String color = optionalField(edit.color(), 7, "颜色");
        if (color != null && !color.matches("#[0-9a-fA-F]{6}")) {
            throw new ServiceException("颜色格式无效", 400);
        }
        return new Values(name, grade, year, subject(edit.subject()), TextbookOptions.normalizeVersion(edit.textbookVersion()),
                phone, color == null ? null : color.toLowerCase(Locale.ROOT));
    }

    private static String subject(String value) {
        String code = optionalField(value, 40, "学科");
        if (code == null) {
            return null;
        }
        return switch (code.toUpperCase(Locale.ROOT)) {
            case "1", "MATH", "数学" -> "MATH";
            case "2", "SCIENCE", "科学" -> "SCIENCE";
            case "3", "CHINESE", "语文" -> "CHINESE";
            case "4", "ENGLISH", "英语" -> "ENGLISH";
            default -> throw new ServiceException("学科无效", 400);
        };
    }

    private static String optionalField(String raw, int maximum, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        if (value.length() > maximum) {
            throw new ServiceException(field + "最多" + maximum + "个字符", 400);
        }
        return value;
    }

    private static long version(String raw) {
        try {
            if (raw != null && raw.matches("0|[1-9][0-9]{0,18}")) {
                return Long.parseLong(raw);
            }
        } catch (NumberFormatException ignored) {
            // Values longer than the positive signed BIGINT range are invalid.
        }
        throw new ServiceException("请提供有效的档案版本", 400);
    }

    private static long positive(long id) {
        if (id < 1) {
            throw new ServiceException("学生ID无效", 400);
        }
        return id;
    }

    private static Row require(Row row) {
        if (row == null) {
            throw new ServiceException("学生档案不存在", 404);
        }
        return row;
    }

    private static void checkVersion(Row current, long version) {
        if (current.rowVersion() != version) {
            throw conflict();
        }
    }

    private static ServiceException conflict() {
        return new ServiceException("学生档案已变化，请刷新后重试", 409);
    }
}
