package com.tomatolive.identity.internal;

import java.util.UUID;

record MeResponse(UUID id, String role, String email, String displayName) {}
