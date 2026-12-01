package finwallet_api.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Locale;

public record ForgotPasswordRequest(@NotBlank @Email @Size(max = 255) String email) {

    public String normalizedEmail() {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return "ForgotPasswordRequest[redacted]";
    }
}
