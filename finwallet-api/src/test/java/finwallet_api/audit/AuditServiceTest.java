package finwallet_api.audit;

import finwallet_api.audit.dto.AuditEvent.Outcome;
import finwallet_api.audit.dto.AuditEvent.Reason;
import finwallet_api.audit.dto.AuditEvent.Resource;
import finwallet_api.audit.dto.AuditEvent.Type;
import finwallet_api.audit.repository.AuditEventRepository;
import finwallet_api.audit.service.AuditService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuditServiceTest {

    @Test
    void independentWriteFailureRollsBackAndLeavesTheOriginalDenialAvailable() {
        var repository = mock(AuditEventRepository.class);
        var transactions = mock(PlatformTransactionManager.class);
        var transaction = new SimpleTransactionStatus();
        when(transactions.getTransaction(argThat(definition ->
                definition.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW)))
                .thenReturn(transaction);
        doThrow(new DataAccessResourceFailureException("database unavailable")).when(repository)
                .append(eq(Type.LOGIN), isNull(), eq(Resource.ACCOUNT), isNull(), eq(Outcome.FAILURE),
                        any(), eq(Reason.INVALID_CREDENTIALS));

        var service = new AuditService(repository, transactions);
        assertDoesNotThrow(() -> service.loginFailed(Reason.INVALID_CREDENTIALS));
        verify(transactions).rollback(transaction);
    }
}
