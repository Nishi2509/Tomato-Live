package com.tomatolive.order.api;

import java.util.List;

/** One page of orders. */
public record OrderPageResponse(List<OrderResponse> items, int page, int size, long totalElements, int totalPages) {}
