package com.ruoyi.knowledge.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory.Resolution;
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
                                          String term) {
        subject = required(subject, "学科");
        stage = required(stage, "学段");
        textbookVersion = TextbookOptions.normalizeVersion(required(textbookVersion, "教材版本"));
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
            return new KbTeacherTextbookDirectory(Resolution.NOT_FOUND, null, List.of());
        }

        KbOutline query = new KbOutline();
        query.setSubject(subject);
        query.setTextbookVersion(textbookVersion);
        query.setGrade(grade);
        query.setTerm(term);
        List<KbOutline> matches = outlineMapper.selectConfirmedTeacherDirectory(query);
        if (matches.isEmpty()) {
            return new KbTeacherTextbookDirectory(Resolution.NOT_FOUND, null, List.of());
        }
        if (matches.size() > 1) {
            return new KbTeacherTextbookDirectory(Resolution.AMBIGUOUS, null, List.of());
        }

        KbOutline outline = matches.get(0);
        List<KbTeacherTextbookDirectory.Node> nodes = nodeMapper.selectTeacherDirectoryNodes(outline.getId())
                .stream().map(KbTeacherTextbookDirectoryService::toNode).toList();
        return new KbTeacherTextbookDirectory(Resolution.MATCHED,
                new KbTeacherTextbookDirectory.Outline(outline.getId().toString(), outline.getTitle()), nodes);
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
