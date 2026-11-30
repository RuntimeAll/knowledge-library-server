package com.ruoyi.knowledge.review;

import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.service.impl.TextbookOptions;
import java.util.Objects;

/** Verification of an existing textbook without changing its scope or an established edition. */
public final class KbOutlineVerification {
    private KbOutlineVerification() { }

    public static boolean completes(KbOutline current, KbOutline request) {
        if (current == null || !"TEXTBOOK".equals(current.getCatalogKind())
                || !"DRAFT".equals(current.getStatus()) || !"CONFIRMED".equals(request.getStatus())
                || !Objects.equals(current.getRowVersion(), request.getRowVersion())) {
            return false;
        }
        String previousEdition = current.getEdition();
        return (previousEdition == null || previousEdition.isBlank()
                    || Objects.equals(previousEdition.strip(), request.getEdition() == null ? null : request.getEdition().strip()))
                && Objects.equals(current.getCatalogKind(), request.getCatalogKind())
                && Objects.equals(current.getSubject(), request.getSubject())
                && Objects.equals(current.getGrade(), request.getGrade())
                && Objects.equals(current.getTerm(), request.getTerm())
                && Objects.equals(TextbookOptions.normalizeVersion(current.getTextbookVersion()),
                    TextbookOptions.normalizeVersion(request.getTextbookVersion()))
                && Objects.equals(current.getTitle(), request.getTitle())
                && Objects.equals(current.getDescription(), request.getDescription())
                && Objects.equals(current.getRemark(), request.getRemark());
    }
}
