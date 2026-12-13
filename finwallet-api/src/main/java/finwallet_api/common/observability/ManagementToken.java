package finwallet_api.common.observability;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/** A dedicated, read-only scrape credential, unrelated to application sessions or provider credentials. */
public final class ManagementToken {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{32,128}");
    private final byte[] authorization;

    public ManagementToken(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw new IllegalArgumentException("Management requires a dedicated 32–128 character bearer token");
        }
        authorization = ("Bearer " + token).getBytes(StandardCharsets.US_ASCII);
    }

    public static ManagementToken load(String token, String file) {
        if (file == null || file.isBlank()) return new ManagementToken(token);
        if (token != null && !token.isBlank()) {
            throw new IllegalArgumentException("Configure one management credential source");
        }
        try (var input = Files.newInputStream(Path.of(file))) {
            byte[] value = input.readNBytes(131);
            if (value.length > 130) throw new IllegalArgumentException("Invalid management credential file");
            return new ManagementToken(new String(value, StandardCharsets.US_ASCII).stripTrailing());
        } catch (IOException unavailable) {
            throw new IllegalArgumentException("Cannot read management credential file");
        }
    }

    public boolean accepts(String header) {
        return header != null && header.length() == authorization.length
                && MessageDigest.isEqual(authorization, header.getBytes(StandardCharsets.UTF_8));
    }
}
