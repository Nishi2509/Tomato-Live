package com.tomatolive.identity.internal;

import java.util.List;

/** {@code total} counts the filtered rows; {@code pending} all PENDING accounts of the role. */
record AdminUserPage(List<AdminUserItem> items, int page, int size, long total, long pending) {}
