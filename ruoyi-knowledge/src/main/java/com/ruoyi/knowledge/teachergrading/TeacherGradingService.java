package com.ruoyi.knowledge.teachergrading;

import com.github.pagehelper.PageHelper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.mapper.PersonalStudentMapper;
import com.ruoyi.knowledge.mapper.TeacherGradingMapper;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Row;
import com.ruoyi.knowledge.review.KbQualityRead;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Child;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Event;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Header;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Receipt;
import com.ruoyi.knowledge.teachergrading.GradingJournal.ResponseKey;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Stats;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Write;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Detail;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Edit;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Entry;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Page;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Summary;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TeacherGradingService {
    private final TeacherGradingMapper mapper;
    private final PersonalStudentMapper students;
    private final GradingQuestionBindings bindings;
    private final TeacherGradingSources sources;

    public TeacherGradingService(TeacherGradingMapper mapper, PersonalStudentMapper students,
            GradingQuestionBindings bindings, TeacherGradingSources sources) {
        this.mapper = mapper;
        this.students = students;
        this.bindings = bindings;
        this.sources = sources;
    }

    @Transactional(readOnly = true)
    public Page list(int pageNum, int pageSize, Long student, String sourceRef) {
        if (pageNum < 1 || pageSize < 1 || pageSize > 100 || (student != null && student < 1)) {
            throw GradingRules.invalid("请核对学生编号和页码，每页1至100条");
        }
        long owner = SecurityUtils.getUserId();
        String source = GradingRules.text(sourceRef, 160, "原批次号");
        var page = PageHelper.startPage(pageNum, pageSize).setReasonable(false);
        List<Header> headers;
        try {
            headers = mapper.list(owner, student, source);
        } finally {
            PageHelper.clearPage();
        }
        if (headers.isEmpty()) {
            return new Page(List.of(), page.getTotal());
        }
        var ids = headers.stream().map(Header::id).toList();
        var totals = mapper.totals(owner, ids, null).stream().collect(Collectors.toMap(Stats::recordId, Function.identity()));
        return new Page(headers.stream().map(row -> entry(row, totals.get(row.id()))).toList(), page.getTotal());
    }

    @Transactional(readOnly = true)
    public Detail get(long id, Integer version) {
        long owner = SecurityUtils.getUserId();
        return read(owner, header(owner, id), version);
    }

    @Transactional(readOnly = true)
    public Summary summary(long student) {
        long owner = SecurityUtils.getUserId();
        if (student <= 0) {
            throw GradingRules.invalid("请选择学生");
        }
        var profile = profile(students.find(owner, student));
        var data = mapper.summary(owner, student);
        return new Summary(Long.toString(student), profile.name(), data.recordCount(), data.total(),
                data.reviewed(), data.correct(), data.wrong(), data.partial(), data.pending(), data.corrected(),
                data.earnedScore(), data.maxScore(), mapper.reasons(owner, student));
    }

    @KbQualityRead
    @Transactional
    public Detail save(Edit request) {
        long owner = SecurityUtils.getUserId();
        Edit edit = GradingRules.normalize(request);
        long student = Long.parseLong(edit.studentId());
        String hash = GradingRules.fingerprint(edit);
        // One lock covers all student profiles of the same owner, including cross-student event-key retries.
        if (mapper.lockOwner(owner) == null) {
            throw new ServiceException("教师账号不可用", 403);
        }
        Row profile = profile(students.lock(owner, student));
        if (edit.sourceTaskId() != null) {
            sources.requireConfirmed(edit.sourceTaskId(), edit.sourceResultId(), edit.sourceResultVersion(),
                    edit.sourceManifestHash());
        }
        Receipt previous = mapper.byEvent(owner, edit.eventKey());
        if (previous != null) {
            return replay(owner, student, previous, hash);
        }
        if (profile.archived()) {
            throw new ServiceException("学生已归档，请先恢复档案", 409);
        }
        if (edit.id() == null && edit.sourceRef() != null) {
            Receipt source = mapper.bySource(owner, student, edit.sourceRef());
            if (source != null) {
                Detail original = replay(owner, student, source, hash);
                // Reserve the new event key too, without creating another answer, judgement or business version.
                insertEvent(owner, new Event(edit, hash, source.recordId(), source.version(), "REPLAY"));
                return original;
            }
        }

        List<Write> rows;
        Event event;
        if (edit.id() == null) {
            rows = bindings.initial(edit);
            event = new Event(edit, hash, null, 1, "EVENT");
        } else {
            Header header = header(owner, Long.parseLong(edit.id()));
            checkRevision(edit, header, student);
            rows = timeline(owner, header.id(), header.version()).revise(edit);
            if (mapper.advance(owner, student, header.id(), header.version()) != 1) {
                throw GradingRules.conflict();
            }
            event = new Event(edit, hash, header.id(), header.version() + 1, "EVENT");
        }
        insertEvent(owner, event);
        long id = event.recordId == null ? event.id : event.recordId;
        append(owner, student, id, event, rows);
        return read(owner, header(owner, id), event.version);
    }

    private static void checkRevision(Edit edit, Header header, long student) {
        if (student != header.studentId()) {
            throw GradingRules.absent();
        }
        if (edit.expectedVersion() != header.version() || header.version() == Integer.MAX_VALUE) {
            throw GradingRules.conflict();
        }
        if ((edit.title() != null && !edit.title().equals(header.title()))
                || (edit.subject() != null && !edit.subject().equals(header.subject()))
                || (edit.sourceRef() != null && !edit.sourceRef().equals(header.sourceRef()))
                || (edit.materialId() != null && (!edit.materialId().equals(header.materialId())
                    || !Objects.equals(edit.materialStructureVersion(), header.materialStructureVersion())))) {
            throw GradingRules.invalid("改判或订正不能更换原批次");
        }
    }

    private Detail replay(long owner, long student, Receipt receipt, String hash) {
        if (!receipt.hash().equals(hash)) {
            throw new ServiceException("相同请求标识或原批次号已用于不同内容", 409);
        }
        Header original = header(owner, receipt.recordId());
        if (original.studentId() != student) {
            throw GradingRules.absent();
        }
        return read(owner, original, receipt.version());
    }

    private void insertEvent(long owner, Event event) {
        if (mapper.appendEvent(owner, event) != 1 || event.id == null) {
            throw GradingRules.conflict();
        }
    }

    private void append(long owner, long student, long record, Event event, List<Write> rows) {
        if (rows.isEmpty() || mapper.appendResponses(owner, record, event.version, event, rows) != rows.size()) {
            throw GradingRules.conflict();
        }
        var keys = mapper.keys(owner, record, event.version).stream()
                .collect(Collectors.toMap(ResponseKey::line, ResponseKey::id));
        var children = new ArrayList<Child>();
        for (Write row : rows) {
            Long parent = keys.get(row.line());
            if (parent == null) {
                throw GradingRules.conflict();
            }
            children.addAll(GradingTimeline.children(parent, row.answer()));
        }
        // Keep parameter counts bounded for multi-select, multi-reason submissions.
        for (int start = 0; start < children.size(); start += 500) {
            var part = children.subList(start, Math.min(children.size(), start + 500));
            if (mapper.appendChildren(owner, student, record, event.version, part) != part.size()) {
                throw GradingRules.conflict();
            }
        }
    }

    private Header header(long owner, long id) {
        if (id <= 0) {
            throw GradingRules.invalid("批改单编号无效");
        }
        Header header = mapper.header(owner, id);
        if (header == null) {
            throw GradingRules.absent();
        }
        return header;
    }

    private static Row profile(Row row) {
        if (row == null) {
            throw new ServiceException("学生档案不存在", 404);
        }
        return row;
    }

    private GradingTimeline timeline(long owner, long id, int version) {
        return new GradingTimeline(mapper.responses(owner, id, version), mapper.children(owner, id, version));
    }

    private Detail read(long owner, Header header, Integer requested) {
        int version = requested == null ? header.version() : requested;
        if (version <= 0 || version > header.version()) {
            throw GradingRules.absent();
        }
        var timeline = timeline(owner, header.id(), version);
        var data = mapper.totals(owner, List.of(header.id()), version);
        if (data.size() != 1 || data.get(0).total() != timeline.current().size()) {
            throw GradingRules.conflict();
        }
        var entry = entry(header, data.get(0));
        var source = GradingSourceRef.parse(entry.sourceRef());
        return new Detail(entry.id(), entry.studentId(), entry.studentName(), entry.title(), entry.subject(),
                entry.submittedAt(), entry.sourceRef(), header.materialId(), header.materialStructureVersion(),
                source.taskId(), source.resultId(), source.resultVersion(), source.hash(), version,
                entry.total(), entry.reviewed(), entry.correct(), entry.wrong(), entry.partial(), entry.pending(),
                entry.earnedScore(), entry.maxScore(), timeline.current(), timeline.history());
    }

    private static Entry entry(Header row, Stats stats) {
        if (stats == null) {
            throw GradingRules.conflict();
        }
        return new Entry(Long.toString(row.id()), Long.toString(row.studentId()), row.studentName(),
                row.title(), row.subject(), row.submittedAt(), row.sourceRef(), row.version(), stats.total(),
                stats.reviewed(), stats.correct(), stats.wrong(), stats.partial(), stats.pending(),
                stats.earnedScore(), stats.maxScore());
    }
}
