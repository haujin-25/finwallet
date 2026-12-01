package finwallet_api.user.controller;

import finwallet_api.common.exception.ResourceNotFoundException;
import finwallet_api.common.security.UserPrincipal;
import finwallet_api.user.dto.UserRegistrationRequest;
import finwallet_api.user.dto.UserResponse;
import finwallet_api.user.service.UserService;
import jakarta.validation.Valid;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @PostMapping({"/api/users/register", "/api/auth/register"})
    public ResponseEntity<UserResponse> register(@Valid @RequestBody UserRegistrationRequest request) {
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(userService.register(request));
    }

    @GetMapping("/api/users/email/{email}")
    public UserResponse getUserByEmail(@PathVariable String email, @AuthenticationPrincipal UserPrincipal principal) {
        if (principal == null || !principal.email().equals(email.toLowerCase(Locale.ROOT))) {
            throw new ResourceNotFoundException("User not found");
        }
        return userService.findOwnProfile(principal.id(), principal.email());
    }
}
