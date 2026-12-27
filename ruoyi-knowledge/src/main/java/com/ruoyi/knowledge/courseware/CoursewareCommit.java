package com.ruoyi.knowledge.courseware;

import com.ruoyi.knowledge.review.KbQualityWrite;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Separate Spring proxy: enter the review barrier before the outer transaction and hold
 * it through commit. Object uploads must finish before entering this short section. */
@Service
public class CoursewareCommit {
    @KbQualityWrite
    @Transactional
    public Courseware.Row publish(Supplier<Courseware.Row> operation) {
        return operation.get();
    }
}
