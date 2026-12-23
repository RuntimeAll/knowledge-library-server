package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.domain.KbKp;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.review.ReviewModels;
import com.ruoyi.knowledge.review.ReviewedQuestionRevision;
import com.ruoyi.knowledge.search.index.SearchIndex;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Publish only IDs. The worker rereads public content. Its cursor also reconciles missed changes. */
@Aspect
@Component
@Order(-101)
public class SearchChanges {
    private static final String SERVICES="com.ruoyi.knowledge.service.impl.";
    private static final String Q=SERVICES+"KbQuestionServiceImpl.";
    private static final String KP=SERVICES+"KbKpServiceImpl.";
    private static final String REVIEW="com.ruoyi.knowledge.review.KbReviewService.";
    private final SearchIndex index;

    public SearchChanges(SearchIndex index) { this.index=index; }

    @AfterReturning(pointcut="execution(* "+Q+"createImportedQuestion(..)) || execution(* "+Q+"updateImportedQuestion(..))"
            +" || execution(* "+Q+"deriveImportedQuestion(..)) || execution(* "+Q+"updateMetadata(..))"
            +" || execution(* "+Q+"updateDifficultyMetadata(..))",returning="row")
    public void saved(KbQuestion row) {
        if (row!=null) { offer("QUESTION",row.getId()); }
    }

    @AfterReturning(pointcut="execution(* "+KP+"create(..)) || execution(* "+KP+"update(..))",returning="row")
    public void point(KbKp row) {
        if (row!=null) { offer("KP",row.getId()); }
    }

    @AfterReturning("execution(* "+Q+"delete(..)) && args(ids)")
    public void removed(Long[] ids) {
        for (Long id:ids) { offer("QUESTION",id); }
    }

    @AfterReturning("execution(* "+KP+"delete(..)) && args(ids)")
    public void removedPoints(Long[] ids) {
        for (Long id:ids) { offer("KP",id); }
    }

    @AfterReturning(pointcut="execution(* "+REVIEW+"act(..))",returning="result")
    public void reviewed(ReviewModels.Receipt result) {
        if (result==null) { return; }
        question(result.questionId());
        if (result.affectedQuestionIds()!=null) { result.affectedQuestionIds().forEach(this::question); }
    }

    @AfterReturning(pointcut="execution(* "+REVIEW+"approveBatch(..))",returning="batch")
    public void reviewedBatch(ReviewModels.BatchResult batch) {
        if (batch!=null) { batch.items().forEach(item->reviewed(item.receipt())); }
    }

    @AfterReturning(pointcut="execution(* "+REVIEW+"autoApproveBatch(..))",returning="batch")
    public void automatic(ReviewModels.AutoBatchResult batch) {
        if (batch!=null) {
            batch.items().stream().filter(item->"APPROVED".equals(item.status())).forEach(item->question(item.questionId()));
        }
    }

    @AfterReturning(pointcut="execution(* com.ruoyi.knowledge.review.KbReviewedQuestionRevisionService.revise(..))",
            returning="result")
    public void revised(ReviewedQuestionRevision.Result result) {
        if (result!=null && "APPROVED".equals(result.status())) { question(result.questionId()); }
    }

    private void question(String id) {
        if (id!=null) {
            try { offer("QUESTION",Long.valueOf(id)); }
            catch (NumberFormatException ignored) { /* Reconciliation handles unparseable legacy receipts. */ }
        }
    }

    private void offer(String kind, Long id) {
        if (id==null || id<=0) { return; }
        var change=new SearchIndex.Changed(kind,id);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { index.changed(change); }
            });
        } else { index.changed(change); }
    }
}
