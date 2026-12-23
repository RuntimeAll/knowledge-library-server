package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.review.ReviewModels;
import com.ruoyi.knowledge.search.index.SearchIndex;
import com.ruoyi.knowledge.service.impl.KbQuestionServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class SearchChangesTest {
    private final SearchIndex index=mock(SearchIndex.class);
    private final SearchChanges changes=new SearchChanges(index);

    @AfterEach void reset() {
        TransactionSynchronizationManager.clear();
    }

    @Test void matchingServiceMethodsReindexOnlyAfterCommit() {
        var service=mock(KbQuestionServiceImpl.class);
        var factory=new AspectJProxyFactory(service);
        factory.setProxyTargetClass(true);
        factory.addAspect(changes);
        KbQuestionServiceImpl proxy=factory.getProxy();
        var q=new KbQuestion();
        q.setId(81L);
        when(service.updateMetadata(q)).thenReturn(q);
        TransactionSynchronizationManager.initSynchronization();
        proxy.updateMetadata(q);
        proxy.delete(new Long[]{90L});
        verifyNoInteractions(index);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(index).changed(new SearchIndex.Changed("QUESTION",81));
        verify(index).changed(new SearchIndex.Changed("QUESTION",90));
        verifyNoMoreInteractions(index);
    }

    @Test void rollbackLeavesNoWork() {
        TransactionSynchronizationManager.initSynchronization();
        changes.removedPoints(new Long[]{9L});
        TransactionSynchronizationManager.getSynchronizations().forEach(s->s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verifyNoInteractions(index);
    }

    @Test void automaticReviewSkipsDryRunsAndFailures() {
        changes.automatic(new ReviewModels.AutoBatchResult(List.of(item("DRY_RUN","82"),item("FAILED","83"),
                item("APPROVED","84"))));
        verify(index).changed(new SearchIndex.Changed("QUESTION",84));
        verifyNoMoreInteractions(index);
    }

    private static ReviewModels.AutoItemResult item(String status,String id) {
        return new ReviewModels.AutoItemResult(id,"client",status,null,null,null,null,null,null,null,List.of());
    }
}
