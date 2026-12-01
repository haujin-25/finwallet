package finwallet_api.auth.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;

public record ResetPasswordRequest(String token, @NotBlank @Size(min = 8, max = 72) String newPassword) {

    @AssertTrue(message = "New password must fit within BCrypt's 72-byte limit")
    public boolean isPasswordWithinBcryptLimit() {
        return newPassword == null || (newPassword.length() <= 72 && newPassword.getBytes(StandardCharsets.UTF_8).length <= 72);
    }

    @Override
    public String toString() {
        return "ResetPasswordRequest[redacted]";
    }
}
