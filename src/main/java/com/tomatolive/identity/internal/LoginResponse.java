package com.tomatolive.identity.internal;

import java.util.UUID;

record LoginResponse(String accessToken, String tokenType, long expiresIn, String role, UUID actorId) {}
