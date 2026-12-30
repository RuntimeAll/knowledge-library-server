package com.ruoyi.knowledge.personalquestion;

import static com.ruoyi.knowledge.personalquestion.PersonalTeachingRecord.conflict;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.mapper.PersonalQuestionMapper;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.AssetRef;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import com.ruoyi.knowledge.personalquestion.PersonalTeachingRepository.Target;
import com.ruoyi.knowledge.review.KbQualityRead;
import java.util.HashSet;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** One owner-scoped, independently reviewed Feishu question per short transaction. */
@Service
public class PersonalTeachingService {
    private final PersonalQuestionMapper copies;
    private final QuestionSharedContentService history;
    private final PersonalTeachingRepository ledger;

    public PersonalTeachingService(PersonalQuestionMapper copies, QuestionSharedContentService history,
                                   PersonalTeachingRepository ledger) {
        this.copies = copies;
        this.history = history;
        this.ledger = ledger;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Result(String questionId, String rowVersion, String contentRevisionId, boolean linked,
                         String kpId, String kpName, String kpVersion, String nodeId, String nodeName,
                         String nodeVersion, String outlineId, String outlineName, String outlineVersion,
                         String methodId, String methodCode, String methodName, String definitionVersion,
                         String evidenceRef, String reviewRef, boolean solutionVerified) {}

    private record State(CopyRow row, ObjectNode snapshot) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Result inspect(long id) {
        long owner = owner(id);
        return view(owner, read(owner, id, false));
    }

    @KbQualityRead
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result apply(long id, JsonNode verifiedPermit) {
        long owner = owner(id);
        PersonalTeachingRecord request = PersonalTeachingRecord.parse(verifiedPermit);
        if (request.owner() != owner || request.question() != id) {
            throw new ServiceException("审核凭据与本人题目不一致", 403);
        }
        State state = read(owner, id, true);
        CopyRow row = state.row();
        Target target = ledger.confirm(row.subject(), request);
        Result prior = view(owner, state);
        if (request.replayed(state.snapshot())) {
            if (!prior.linked()) throw conflict();
            return prior;
        }
        if (row.rowVersion() != request.version() || row.contentRevisionId() != request.revision()) {
            throw conflict();
        }
        var answers = request.verified() ? PersonalTeachingRecord.answers(row, state.snapshot())
                : List.<PersonalTeachingRecord.Body>of();
        if (prior.linked()) {
            if (!prior.methodId().equals(Long.toString(request.method()))
                    || !prior.nodeId().equals(Long.toString(request.node()))
                    || !prior.kpId().equals(Long.toString(request.kp()))) throw conflict();
            if (prior.solutionVerified() || answers.isEmpty()) return prior;
        }
        request.attach(state.snapshot(), target.name());
        if (copies.touchCopy(owner, id, row.rowVersion()) != 1) throw conflict();
        List<Long> assets = copies.copyAssets(owner, List.of(id)).stream().map(AssetRef::assetId).toList();
        var updated = PersonalQuestionSnapshot.withIdentity(state.snapshot(), id, row.rowVersion() + 1);
        long revision = history.savePersonal(id, row.rowVersion() + 1, updated,
                PersonalQuestionSnapshot.stemHash(row.stemHtml()), assets, SecurityUtils.getUsername());
        if (revision == request.revision()) throw conflict();
        if (!answers.isEmpty()) ledger.record(revision, request, answers);
        State saved = read(owner, id, false);
        Result result = view(owner, saved);
        if (!result.linked() || saved.row().contentRevisionId() != revision
                || saved.row().rowVersion() != row.rowVersion() + 1
                || !request.replayed(saved.snapshot()) || !answers.isEmpty() != result.solutionVerified()) {
            throw conflict();
        }
        return result;
    }

    private static long owner(long id) {
        if (id <= 0) throw new ServiceException("题目编号无效", 400);
        long owner = SecurityUtils.getUserId();
        if (SecurityUtils.isAdmin(owner) || "yumi-materials".equals(SecurityUtils.getUsername())) {
            throw new ServiceException("请使用本人教师账号", 403);
        }
        return owner;
    }

    private State read(long owner, long id, boolean lock) {
        CopyRow row = lock ? copies.lockCopy(owner, id) : copies.copy(owner, id);
        if (row == null || row.sourceQuestionId() != null) throw new ServiceException("未找到本人直录题", 404);
        var stored = copies.copySnapshot(owner, id);
        if (stored == null || row.contentRevisionId() == null || stored.revisionId() != row.contentRevisionId()) {
            throw conflict();
        }
        var snapshot = PersonalQuestionSnapshot.parse(stored.snapshot());
        var source = snapshot.path("sourceSnapshot");
        if (!"feishu".equals(source.path("channel").asString(""))) throw conflict();
        var origin = copies.intakeOrigin(owner, source.path("sourceKey").asString(""));
        if (origin == null || origin.copyId() == null || origin.copyId() != id) throw conflict();
        return new State(row, snapshot);
    }

    private Result view(long owner, State state) {
        CopyRow row = state.row();
        JsonNode stamp = PersonalTeachingRecord.stamp(state.snapshot());
        Target target = ledger.current(owner, row);
        String id = Long.toString(row.id());
        String version = Long.toString(row.rowVersion());
        String revision = row.contentRevisionId().toString();
        if (target == null || !applicable(stamp, target)) {
            return new Result(id, version, revision, false, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null, null, false);
        }
        String evidence = stamp.path("evidenceRef").asString(null);
        String review = stamp.path("reviewRef").asString(null);
        boolean verified = false;
        if (evidence != null && review != null) {
            var expected = PersonalTeachingRecord.answers(row, state.snapshot()).stream()
                    .map(PersonalTeachingRecord.Body::part).toList();
            if (!expected.isEmpty()) {
                var actual = ledger.verifiedParts(row.contentRevisionId(), target, evidence, review);
                verified = actual.size() == expected.size() && new HashSet<>(actual).equals(new HashSet<>(expected));
            }
        }
        return new Result(id, version, revision, true, Long.toString(target.kp()), target.kpName(),
                Long.toString(target.kpVersion()), Long.toString(target.node()), target.nodeName(),
                Long.toString(target.nodeVersion()), Long.toString(target.outline()), target.outlineName(),
                Long.toString(target.outlineVersion()), Long.toString(target.method()), target.code(),
                target.name(), Integer.toString(target.definition()), evidence, review, verified);
    }

    private static boolean applicable(JsonNode stamp, Target target) {
        if (!stamp.isObject()) return true;
        return stamp.path("definitionVersion").asInt(-1) == target.definition()
                && stamp.path("kpVersion").asLong(-1) == target.kpVersion()
                && stamp.path("nodeVersion").asLong(-1) == target.nodeVersion()
                && stamp.path("outlineVersion").asLong(-1) == target.outlineVersion();
    }
}
