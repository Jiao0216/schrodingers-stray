package com.catrescue.api.auth.dto;

/**
 * The logged-in user. {@code token} is a signed JWT to send back as {@code Authorization: Bearer <token>};
 * {@code expiresAt} is its expiry in epoch milliseconds. Both are null when only the user is being described.
 */
public record AuthUserResponse(long id, String email, String displayName, String token, Long expiresAt) {
}
