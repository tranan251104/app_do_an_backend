package vn.anpay.backend.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record FirebaseRecoveryRequest(
        @NotBlank @Size(max = 32) String phoneNumber,
        @NotBlank @Size(max = 4096) String firebaseIdToken
) {}
