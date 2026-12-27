package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;

import com.ruoyi.knowledge.personallibrary.LibraryModels.Slot;
import com.ruoyi.knowledge.personallibrary.PersonalBlobs.Piece;
import com.ruoyi.knowledge.personallibrary.PersonalExpiryRepository.Owner;
import com.ruoyi.knowledge.personallibrary.PersonalExpiryRepository.Pending;
import com.ruoyi.knowledge.storage.KbStorageProperties;
import com.ruoyi.knowledge.storage.ObjectStorage;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * No HTTP delete route. Enable only after a read-only review and verification of the backup policy.
 * Step 1 commits the fence. Step 2 performs idempotent I/O without holding the library write lock.
 * Step 3 verifies the fence and removes the accounted bytes. A failed step is retried next sweep.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(prefix="knowledge.personal-library",name={"expiry-enabled","backup-ready"},havingValue="true")
class PersonalRetentionWorker {
    private static final Logger LOG = LoggerFactory.getLogger(PersonalRetentionWorker.class);
    private final PersonalLibraryRepository library;
    private final PersonalExpiryRepository expiry;
    private final PersonalBlobs blobs;
    private final ObjectStorage objects;
    private final KbStorageProperties storage;
    private final TransactionTemplate transaction;
    private long cursor;

    PersonalRetentionWorker(PersonalLibraryRepository library, PersonalExpiryRepository expiry, PersonalBlobs blobs,
                            ObjectStorage objects, KbStorageProperties storage, PlatformTransactionManager manager) {
        this.library=library;
        this.expiry=expiry;
        this.blobs=blobs;
        this.objects=objects;
        this.storage=storage;
        transaction=new TransactionTemplate(manager);
    }

    @Scheduled(fixedDelayString="${knowledge.personal-library.expiry-interval-ms:600000}")
    public void sweep() {
        List<Owner> batch=expiry.next(cursor);
        if (batch.isEmpty()) { cursor=0; return; }
        for (Owner owner : batch) {
            cursor=owner.id();
            try {
                transaction.executeWithoutResult(x->prepare(library.open(owner.id(),owner.space(),true),Instant.now(),expiry));
                for (Pending job : expiry.pending(owner.space())) {
                    try {
                        var parts=blobs.parts(job.space(),job.upload());
                        erase(objects, storage, job, parts);
                        transaction.executeWithoutResult(x->{
                            var t=library.open(owner.id(),owner.space(),true);
                            expiry.finish(job,parts.size());
                            t.seq++; library.publish(t);
                        });
                    } catch (RuntimeException failed) {
                        LOG.warn("Private blob GC pending retry [{}] {}",job.upload(),failed.getClass().getSimpleName());
                    }
                }
            } catch (RuntimeException failed) {
                LOG.warn("Private library GC skipped owner [{}] {}", owner.id(),failed.getClass().getSimpleName());
            }
        }
    }

    static void prepare(LibraryTransaction t, Instant now, PersonalExpiryRepository expiry) {
        long seq=t.seq;
        var live=new HashSet<String>();
        var retired=new HashSet<String>();
        var reviewed=PersonalRetention.decisions(t,now);
        int remaining=12;
        for(var decision:reviewed) {
            var e=decision.edition();
            if (decision.expired(now) && remaining>0) {
                remaining--;
                // Preserve the immutable identity, hash, version chain and operation receipts.
                expiry.release(t.space,e.editionId);
                retired.add(e.editionId);
                e.files=e.files.stream().map(f->new Slot(f.slot(),null,f.memberId(),f.sha256(),f.size(),
                        f.pages(),f.mimeType(),f.itemId(),f.editionId())).toList();
                e.retentionState="PURGED";
                t.save(e);
            } else {
                PersonalRetention.apply(t,decision,now);
                for(var file:e.files) { if(file.blobId()!=null) { live.add(file.blobId()); } }
            }
        }
        expiry.releaseBlankDrafts(t.space,retired);
        expiry.fence(t.space,live,now);
        if(t.seq!=seq) { t.db.publish(t); }
    }

    /** Only the exact immutable, private per-part keys created by PersonalBlobs.put are eligible. */
    static void erase(ObjectStorage objects, KbStorageProperties storage, Pending job, List<Piece> parts) {
        check(job.bucket()!=null && job.bucket().equals(storage.getBucket()) && job.size()>0
                && parts.size()==(job.size()-1)/PersonalBlobs.PART+1,"回收分片凭据不完整",409);
        String prefix=storage.getPrefix()+"/personal/"+id(job.space())+"/"+id(job.upload())+"/";
        for(int n=0;n<parts.size();n++) {
            Piece p=parts.get(n);
            check(p.n()==n && p.hash().matches("[0-9a-f]{64}") && (prefix+n+"-"+p.hash()).equals(p.key()),
                    "回收分片不在私人对象范围",409);
        }
        for (Piece p : parts) {
            var stored=objects.stat(job.bucket(),p.key());
            if(stored==null) { continue; } // Previous attempt interrupted between object and metadata removal.
            check(p.hash().equals(stored.sha256()) && Objects.equals(p.version(),stored.versionId())
                    && stored.contentLength()==Math.min(PersonalBlobs.PART,job.size()-(long)p.n()*PersonalBlobs.PART),
                    "回收分片与存储记录不一致",409);
            objects.delete(job.bucket(),p.key(),p.version());
            check(objects.stat(job.bucket(),p.key())==null,"尚未确认分片释放",503);
        }
    }
}
