package com.tomatolive.identity.internal;

import java.util.UUID;

record AdminAccountResponse(UUID id, String name, String email) {}
