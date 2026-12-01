package finwallet_api.auth.mail;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
class SmtpPasswordResetMailSender implements PasswordResetMailSender {

    private final JavaMailSender sender;
    private final String from;

    SmtpPasswordResetMailSender(JavaMailSender sender, @Value("${finwallet.auth.recovery.mail-from}") String from) {
        this.sender = sender;
        this.from = from;
    }

    @Override
    public void send(String recipient, URI link) {
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(recipient);
        message.setSubject("Reset your FinWallet password");
        message.setText("""
                Open this link to reset your FinWallet password:
                %s

                This link is valid for 15 minutes from issuance and can be used once.
                If you did not request a reset, you can ignore this email.
                """.formatted(link));
        sender.send(message);
    }
}
