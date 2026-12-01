package finwallet_api.auth.mail;

import java.net.URI;

public interface PasswordResetMailSender {

    void send(String recipient, URI link);
}
