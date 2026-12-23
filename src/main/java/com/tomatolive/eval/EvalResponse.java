package com.tomatolive.eval;

import java.util.List;
import java.util.UUID;

/** Exactly the shape the evaluator parses. Do not add fields. */
record EvalResponse(List<Rider> riders, List<Restaurant> restaurants, List<Customer> customers) {

    record Rider(UUID id, String token, int capacity) {}

    record Restaurant(UUID id, String token) {}

    record Customer(UUID id, String token) {}
}
