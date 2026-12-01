package com.ruoyi.knowledge.catalog;

import com.ruoyi.knowledge.domain.KbSource;
import java.util.ArrayList;
import java.util.List;

/** Current source facts. Intake evidence and per-question verification are recorded separately. */
public record KbExamSourcePreflight(
        String sourceId, String sourceKind, String status, String authenticityStatus, List<String> missingFields) {
    public static KbExamSourcePreflight inspect(KbSource source, boolean verifiedIdentity) {
        String kind = source.getSourceKind();
        KbExamDetail exam = source.getExamDetail();
        String status;
        List<String> missing = List.of();
        if (!"EXAM".equals(kind)) {
            status = "NON_EXAM_SOURCE";
        } else if (exam != null && ("SIMULATED".equals(exam.getPaperNature())
                || "RECONSTRUCTED".equals(exam.getPaperNature()) || "COMPILED".equals(exam.getPaperNature()))) {
            status = "NON_ADMINISTERED_PAPER";
        } else {
            missing = missingForVerification(source);
            if ("REJECTED".equals(source.getAuthenticityStatus())) {
                status = "REJECTED_EXAM_SOURCE";
            } else if (verifiedIdentity && missing.isEmpty()) {
                status = "VERIFIED_EXAM_SOURCE";
            } else {
                status = "EXAM_CANDIDATE";
            }
        }
        return new KbExamSourcePreflight(source.getId().toString(), kind, status, source.getAuthenticityStatus(), missing);
    }

    public static List<String> missingForVerification(KbSource source) {
        List<String> fields = new ArrayList<>();
        KbExamDetail exam = source.getExamDetail();
        if (source.getProfile() == null || empty(source.getProfile().getSubject())) fields.add("profile.subject");
        if (exam == null || !"ACTUAL_ADMINISTERED".equals(exam.getPaperNature())) fields.add("examDetail.paperNature");
        if (exam == null || empty(exam.getExamPurpose())) fields.add("examDetail.examPurpose");
        if (exam == null || exam.getExamYear() == null || exam.getExamYear() < 1 || exam.getExamYear() > 9999
                || exam.getExamDate() != null && exam.getExamDate().getYear() != exam.getExamYear()) {
            fields.add("examDetail.examYear");
        }
        if (exam == null || empty(exam.getOrganizerName()) && empty(exam.getSchoolName())) {
            fields.add("examDetail.organizerName|examDetail.schoolName");
        }
        if (source.getRegions() == null || source.getRegions().stream().noneMatch(KbExamSourcePreflight::examScope)) {
            fields.add("regions.EXAM_SCOPE");
        }
        if (exam == null || exam.getEvidenceAssetId() == null) fields.add("examDetail.evidenceAssetId");
        if (exam == null || empty(exam.getVerificationNote())) fields.add("examDetail.verificationNote");
        return List.copyOf(fields);
    }

    private static boolean examScope(KbRegionLink link) {
        return link != null && "EXAM_SCOPE".equals(link.getRole()) && !empty(link.getRegionCode())
                && !"不详".equals(link.getName()) && !"未知".equals(link.getName());
    }

    private static boolean empty(String value) {
        return value == null || value.isBlank();
    }
}
