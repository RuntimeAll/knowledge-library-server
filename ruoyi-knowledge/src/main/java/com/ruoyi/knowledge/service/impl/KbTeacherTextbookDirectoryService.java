package com.ruoyi.knowledge.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory.Resolution;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory.UnavailableReason;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;

import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KbTeacherTextbookDirectoryService {
    private final KbOutlineMapper outlineMapper;
    private final KbOutlineNodeMapper nodeMapper;

    public KbTeacherTextbookDirectoryService(KbOutlineMapper outlineMapper, KbOutlineNodeMapper nodeMapper) {
        this.outlineMapper = outlineMapper;
        this.nodeMapper = nodeMapper;
    }

    @Transactional(readOnly = true)
    public KbTeacherTextbookDirectory get(String subject, String stage, String textbookVersion, String grade,
                                          String term, String outlineId) {
        subject = required(subject, "学科");
        stage = required(stage, "学段");
        if (textbookVersion != null) {
            textbookVersion = TextbookOptions.normalizeVersion(required(textbookVersion, "教材版本"));
        }
        Long selectedId = selectedOutlineId(outlineId);
        grade = required(grade, "年级");
        term = required(term, "学期");
        TextbookOptions.validate(grade, term);
        if (!List.of("MATH", "SCIENCE").contains(subject)) {
            throw new ServiceException("学科须为 MATH 或 SCIENCE", 400);
        }
        if (!List.of("PRIMARY", "JUNIOR").contains(stage)) {
            throw new ServiceException("学段须为 PRIMARY 或 JUNIOR", 400);
        }

        boolean primaryGrade = grade.charAt(1) <= '6';
        if (stage.equals("PRIMARY") != primaryGrade) {
            return unavailable(selectedId == null ? UnavailableReason.NO_TEXTBOOK : UnavailableReason.OUTLINE_UNAVAILABLE);
        }

        KbOutline query = new KbOutline();
        query.setId(selectedId);
        query.setSubject(subject);
        query.setTextbookVersion(textbookVersion);
        query.setGrade(grade);
        query.setTerm(term);
        List<KbOutline> matches = outlineMapper.selectConfirmedTeacherDirectory(query);
        if (matches.isEmpty()) {
            if (selectedId != null) {
                return unavailable(UnavailableReason.OUTLINE_UNAVAILABLE);
            }
            return unavailable(outlineMapper.existsDraftTeacherDirectory(query)
                    ? UnavailableReason.NO_CONFIRMED_TEXTBOOK : UnavailableReason.NO_TEXTBOOK);
        }
        if (matches.size() > 1) {
            return new KbTeacherTextbookDirectory(Resolution.AMBIGUOUS, null, List.of(), null,
                    matches.stream().map(KbTeacherTextbookDirectoryService::toOutline).toList());
        }

        KbOutline outline = matches.get(0);
        List<KbTeacherTextbookDirectory.Node> nodes = nodeMapper.selectTeacherDirectoryNodes(outline.getId())
                .stream().map(KbTeacherTextbookDirectoryService::toNode).toList();
        return new KbTeacherTextbookDirectory(Resolution.MATCHED, toOutline(outline), nodes, null, List.of());
    }

    private static KbTeacherTextbookDirectory unavailable(UnavailableReason reason) {
        return new KbTeacherTextbookDirectory(Resolution.NOT_FOUND, null, List.of(), reason, List.of());
    }

    private static KbTeacherTextbookDirectory.Outline toOutline(KbOutline outline) {
        return new KbTeacherTextbookDirectory.Outline(outline.getId().toString(), outline.getTitle(),
                outline.getEdition(), TextbookOptions.normalizeVersion(outline.getTextbookVersion()));
    }

    private static Long selectedOutlineId(String input) {
        if (input == null) {
            return null;
        }
        if (!input.matches("[1-9][0-9]{0,18}")) {
            throw new ServiceException("教材编号须为有效的正整数", 400);
        }
        try {
            return Long.valueOf(input);
        } catch (NumberFormatException error) {
            throw new ServiceException("教材编号须为有效的正整数", 400);
        }
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new ServiceException("缺少" + label, 400);
        }
        return value.trim();
    }

    private static KbTeacherTextbookDirectory.Node toNode(KbOutlineNode node) {
        return new KbTeacherTextbookDirectory.Node(node.getId().toString(), Objects.toString(node.getParentId(), null),
                node.getTitle(), node.getSortOrder());
    }
}
