package com.ruoyi.knowledge.review;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.domain.KbQuestion;
import java.util.ArrayList;
import java.util.Arrays;

/** Complete teaching-content identity; audit remarks and row versions are intentionally separate. */
public final class KbQuestionFingerprint {
    private KbQuestionFingerprint() { }
    public static String content(KbQuestion q) {
        return hash(q, q.getDifficulty());
    }

    static String contentIgnoringDifficulty(KbQuestion q) {
        return hash(q, null);
    }

    private static String hash(KbQuestion q, String difficulty) {
        var fields = new ArrayList<>(Arrays.<Object>asList(q.getTitle(), q.getStemHtml(),
                q.getAnswerHtml(), q.getAnalysisHtml(), q.getSubject(), q.getQuestionType(),
                q.getContentKind(), q.getCreationKind(), difficulty, q.getSourceNote(),
                q.getLayoutMode(), q.getUnitKind(), q.getPaginationMode(), q.getLayoutNote(),
                q.getItemCount(), q.getKpIds(), q.getAssetIds()));
        if (q.getDifficultyCoefficient() != null) fields.add(q.getStoredDifficultyCoefficient());
        return KbReviewLedger.hash(JSON.toJSONBytes(fields));
    }
}
