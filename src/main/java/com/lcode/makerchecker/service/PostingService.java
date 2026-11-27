package com.lcode.makerchecker.service;

import com.lcode.makerchecker.cbs.CbsClient;
import com.lcode.makerchecker.cbs.CbsOutcomeUnknownException;
import com.lcode.makerchecker.cbs.CbsPostingRequest;
import com.lcode.makerchecker.cbs.CbsPostingResponse;
import com.lcode.makerchecker.repository.PostingAttemptRepository;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PostingService {
    private static final Logger LOG=LoggerFactory.getLogger(PostingService.class);
    private final PostingAttemptRepository repository;
    private final CbsClient cbs;
    private final PostingOperatorService operators;
    private final TransactionTemplate transactions;
    private final int leaseSeconds;

    public PostingService(PostingAttemptRepository repository,CbsClient cbs,PlatformTransactionManager manager,
            PostingOperatorService operators,@Value("${makerchecker.cbs.operation-lease-seconds:120}") int leaseSeconds) {
        if (leaseSeconds<5 || leaseSeconds>3600) throw new IllegalArgumentException("Posting lease must be 5-3600 seconds");
        this.repository=repository; this.cbs=cbs; this.operators=operators;
        this.transactions=new TransactionTemplate(manager); this.leaseSeconds=leaseSeconds;
    }

    @Transactional(propagation=Propagation.NEVER)
    public PostingResult postApproved(long auth,String key) { return post(auth,key,null); }

    @Transactional(propagation=Propagation.NEVER)
    public PostingResult retryApproved(long auth,String key,long expectedAttempt,long session,String token) {
        if (expectedAttempt<=0) throw new IllegalArgumentException("Expected attempt is required");
        return post(auth,key,new Operator(session,token,expectedAttempt));
    }

    private PostingResult post(long auth,String key,Operator operator) {
        if (auth<=0 || key==null || key.isBlank() || key.length()>100) throw new IllegalArgumentException("Invalid posting request");
        Decision decision=transactions.execute(status->authorized(operator,auth,()->preparePost(auth,key,operator)));
        if (decision==null) throw new IllegalStateException("Could not initialize posting");
        if (!decision.fresh()) return result(decision.id(),decision.status(),"This posting attempt was already recorded");
        final CbsPostingResponse response;
        // The persisted intent commits before CBS. No database lock or connection is held during delivery.
        try {
            response=cbs.post(new CbsPostingRequest(auth,"MC-AUTH-"+auth));
        } catch (CbsOutcomeUnknownException unknown) {
            LOG.warn("CBS outcome unknown for authorization {}",auth);
            return uncertain(decision,"CBS outcome is unknown; reconcile before retrying");
        } catch (RuntimeException failure) {
            LOG.warn("CBS call returned no definite outcome for authorization {} ({})",auth,failure.getClass().getSimpleName());
            return uncertain(decision,"CBS outcome could not be confirmed; reconcile before retrying");
        }
        if (response==null) return uncertain(decision,"CBS returned no result; reconcile before retrying");
        if (response.status()==CbsPostingResponse.Status.SUCCESS && response.cbsReference().length()>100)
            return uncertain(decision,"CBS returned an unsupported reference; reconciliation is required");
        return finish(auth,decision,response);
    }

    private Decision preparePost(long auth,String key,Operator operator) {
        repository.lockApprovedAuthorization(auth);
        var existing=repository.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            Map<String,Object> row=existing.get();
            if (number(row,"AUTH_ID")!=auth) throw new PostingStateException("The retry key belongs to another request");
            if (operator!=null && (!(row.get("RETRY_OF_ATTEMPT_ID") instanceof Number parent)
                    || parent.longValue()!=operator.expected())) throw new PostingStateException("The retry key does not match this attempt");
            return existing(row);
        }
        var success=repository.findSuccessfulByAuthorizationId(auth);
        if (success.isPresent()) return existing(success.get());
        if (repository.findPendingByAuthorizationId(auth).isPresent())
            throw new PostingStateException("Posting outcome is unresolved; reconcile before retrying");
        if (operator!=null) {
            var latest=repository.latest(auth);
            if (latest.isEmpty() || number(latest.get(),"POSTING_ATTEMPT_ID")!=operator.expected()
                    || !"FAILED".equals(latest.get().get("POSTING_STATUS")))
                throw new PostingStateException("Only the latest confirmed failed attempt can be retried; refresh the request");
        }
        long id=repository.createPendingAttempt(auth,repository.getNextAttemptNumber(auth),key,operator==null?null:operator.expected());
        String operation=UUID.randomUUID().toString();
        if (!repository.claimOperation(id,operation,leaseSeconds)) throw new PostingStateException("Posting is in progress; refresh the request");
        if (operator!=null) operators.audit("POSTING_RETRY_REQUESTED",auth,id);
        return new Decision(id,"PENDING",true,operation);
    }

    @Transactional(propagation=Propagation.NEVER)
    public PostingResult reconcile(long auth) { return reconcile(auth,null); }

    @Transactional(propagation=Propagation.NEVER)
    public PostingResult reconcileForUser(long auth,long expectedAttempt,long session,String token) {
        if (expectedAttempt<=0) throw new IllegalArgumentException("Expected attempt is required");
        return reconcile(auth,new Operator(session,token,expectedAttempt));
    }

    private PostingResult reconcile(long auth,Operator operator) {
        if (auth<=0) throw new IllegalArgumentException("Invalid request ID");
        Decision decision=transactions.execute(status->authorized(operator,auth,()-> {
            repository.lockApprovedAuthorization(auth);
            var pending=repository.findPendingByAuthorizationId(auth);
            if (pending.isEmpty() || (operator!=null && number(pending.get(),"POSTING_ATTEMPT_ID")!=operator.expected()))
                throw new PostingStateException("The pending attempt changed; refresh the request");
            long id=number(pending.get(),"POSTING_ATTEMPT_ID");
            String operation=UUID.randomUUID().toString();
            if (!repository.claimOperation(id,operation,leaseSeconds))
                throw new PostingStateException("Posting or reconciliation is already in progress; refresh the request");
            if (operator!=null) operators.audit("POSTING_RECONCILIATION_REQUESTED",auth,id);
            return new Decision(id,"PENDING",false,operation);
        }));
        if (decision==null) throw new IllegalStateException("Could not start reconciliation");
        final Optional<CbsPostingResponse> outcome;
        try {
            outcome=cbs.lookup("MC-AUTH-"+auth);
        } catch (RuntimeException failure) {
            LOG.warn("CBS reconciliation unavailable for authorization {} ({})",auth,failure.getClass().getSimpleName());
            return uncertain(decision,"CBS reconciliation is unavailable; retry remains blocked");
        }
        if (outcome==null || outcome.isEmpty())
            return uncertain(decision,"CBS has not confirmed an outcome; retry remains blocked");
        if (outcome.get().status()==CbsPostingResponse.Status.SUCCESS && outcome.get().cbsReference().length()>100)
            return uncertain(decision,"CBS returned an unsupported reference; retry remains blocked");
        return finish(auth,decision,outcome.get());
    }

    private PostingResult finish(long auth,Decision decision,CbsPostingResponse outcome) {
        return transactions.execute(status-> {
            repository.lockApprovedAuthorizationForCompletion(auth);
            Map<String,Object> current=repository.findAttempt(decision.id());
            if (!"PENDING".equals(current.get("POSTING_STATUS")))
                return result(decision.id(),String.valueOf(current.get("POSTING_STATUS")),"Posting status was already updated");
            if (!decision.token().equals(current.get("OPERATION_TOKEN")))
                return result(decision.id(),"PENDING","Another operation owns this attempt; refresh the request");
            boolean success=outcome.status()==CbsPostingResponse.Status.SUCCESS;
            if (success) repository.markSucceeded(decision.id(),outcome.cbsReference());
            else repository.markFailed(decision.id(),bounded(outcome.errorCode(),"CBS_REJECTED",50),
                    bounded(outcome.errorMessage(),"CBS confirmed rejection",500));
            repository.releaseOperation(decision.id(),decision.token());
            return result(decision.id(),success?"SUCCESS":"FAILED",success?"CBS confirmed successful posting":"CBS confirmed rejection; a new retry is permitted");
        });
    }

    private PostingResult uncertain(Decision decision,String message) {
        return transactions.execute(status-> {
            repository.releaseOperation(decision.id(),decision.token());
            var current=repository.findAttempt(decision.id());
            String state=String.valueOf(current.get("POSTING_STATUS"));
            return result(decision.id(),state,"PENDING".equals(state)?message:"Posting status was already confirmed; refresh the request");
        });
    }

    private <T> T authorized(Operator operator,long auth,Supplier<T> action) {
        return operator==null?action.get():operators.authorized(operator.session(),operator.token(),auth,action);
    }
    private static long number(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
    private static Decision existing(Map<String,Object> row) {
        return new Decision(number(row,"POSTING_ATTEMPT_ID"),String.valueOf(row.get("POSTING_STATUS")),false,null);
    }
    private static PostingResult result(long id,String status,String message) { return new PostingResult(id,status,message); }
    private static String bounded(String value,String fallback,int max) {
        if (value==null || value.isBlank()) return fallback;
        String trimmed=value.trim(); return trimmed.substring(0,Math.min(trimmed.length(),max));
    }
    private record Operator(long session,String token,long expected) { }
    private record Decision(long id,String status,boolean fresh,String token) { }
    public record PostingResult(long postingAttemptId,String status,String message) { }
}
