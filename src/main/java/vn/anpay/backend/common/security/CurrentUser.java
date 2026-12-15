package vn.anpay.backend.common.security;

import java.util.UUID;

public record CurrentUser(UUID userId, UUID sessionId) {

}
