package finwallet_api.auth.service;

import finwallet_api.audit.service.AuditService;
import finwallet_api.auth.mail.PasswordResetMailSender;
import finwallet_api.auth.repository.PasswordResetRepository;
import finwallet_api.auth.repository.RefreshSessionRepository;
import java.net.URI;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PasswordRecoveryServiceTest {

    @Test
    void configuredLinkRejectsUntrustedOriginShapesAndUsesFragment() {
        var links = new PasswordResetLink("https://example.test:8443");
        assertThat(links.withToken("abc")).isEqualTo(URI.create("https://example.test:8443/reset-password#token=abc"));
        for (String origin : new String[]{"http://external.test", "https://example.test/other",
                "https://user@example.test", "https://example.test?redirect=another", "//example.test"}) {
            assertThatThrownBy(() -> new PasswordResetLink(origin)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void smtpFailureOccursAfterTheTokenCommitAndDoesNotEscapeTheWorker() {
        var resets = mock(PasswordResetRepository.class);
        var sender = mock(PasswordResetMailSender.class);
        var manager = mock(PlatformTransactionManager.class);
        var transaction = new SimpleTransactionStatus();
        String email = "fixture@example.test";
        when(manager.getTransaction(any())).thenReturn(transaction);
        when(resets.lockActiveAccount(email)).thenReturn(Optional.of(7L));
        doThrow(new MailSendException("Provider diagnostic")).when(sender).send(eq(email), any());
        var recovery = new PasswordRecoveryService(resets, mock(RefreshSessionRepository.class),
                mock(PasswordEncoder.class), sender, new PasswordResetLink("https://example.test"),
                mock(AuditService.class), Runnable::run, manager);

        assertDoesNotThrow(() -> recovery.request(email));
        var calls = inOrder(resets, manager, sender);
        calls.verify(resets).create(eq(7L), any(byte[].class));
        calls.verify(manager).commit(transaction);
        calls.verify(sender).send(eq(email), any(URI.class));
    }
}
