package com.tomatolive.support.ask;

import com.tomatolive.order.OrderQueries;
import com.tomatolive.order.OrderView;
import com.tomatolive.shared.security.CurrentActor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The six tools of one ask request, executed server-side with the caller's identity (ADR-0015).
 * Ownership is checked here, on every call and for every order id the model passes, so the model
 * can only ever read what the caller may read. Results are plain data with snake_case keys; they
 * hold no free text typed by a user (no cancel reason, no names), so they cannot carry instructions.
 */
final class AskTools {

    private static final Logger log = LoggerFactory.getLogger(AskTools.class);

    static final String GET_ORDER = "get_order";
    static final String GET_RIDER_LOCATION = "get_rider_location";
    static final String GET_ETA = "get_eta";
    static final String GET_DISPATCH_HISTORY = "get_dispatch_history";
    static final String CLASSIFY_DELAY = "classify_delay";
    static final String LIST_MY_ACTIVE_ORDERS = "list_my_active_orders";

    private static final Set<String> KNOWN =
            Set.of(GET_ORDER, GET_RIDER_LOCATION, GET_ETA, GET_DISPATCH_HISTORY, CLASSIFY_DELAY, LIST_MY_ACTIVE_ORDERS);

    private static final int MAX_RESULT_CHARS = 8000;

    private final CurrentActor actor;
    private final UUID scopedOrderId;
    private final OrderQueries orders;
    private final OrderFactsLoader loader;
    private final AskReads reads;
    private final JsonMapper mapper;
    private final Map<UUID, OrderFacts> cache = new HashMap<>();
    private final Set<String> used = new LinkedHashSet<>();
    private boolean scopedOrderRead;

    /** @param scopedOrderId the order the question is about; the default for tool calls without an order_id */
    AskTools(
            CurrentActor actor,
            UUID scopedOrderId,
            OrderFacts scopedFacts,
            OrderQueries orders,
            OrderFactsLoader loader,
            AskReads reads,
            JsonMapper mapper) {
        this.actor = actor;
        this.scopedOrderId = scopedOrderId;
        this.orders = orders;
        this.loader = loader;
        this.reads = reads;
        this.mapper = mapper;
        if (scopedFacts != null) {
            cache.put(scopedFacts.order().id(), scopedFacts);
        }
    }

    /** True when the actor may read this order: its customer, or an admin. */
    static boolean mayView(CurrentActor actor, OrderView order) {
        return actor.isAdmin() || actor.id().equals(order.customerId());
    }

    /** Known tool names in the order they were first executed (refused calls included, unknown names never). */
    List<String> used() {
        return List.copyOf(used);
    }

    /** True once get_order succeeded for the order the question is about (the grounding precondition). */
    boolean scopedOrderRead() {
        return scopedOrderRead;
    }

    /** Runs one tool call and returns the JSON text for the tool message. Never throws. */
    String execute(String name, String argumentsJson) {
        if (KNOWN.contains(name)) {
            used.add(name);
        }
        Map<String, Object> result;
        try {
            result = run(name, argumentsJson);
        } catch (JacksonException | IllegalArgumentException e) {
            result = error("invalid_arguments");
        } catch (RuntimeException e) {
            log.warn("tool {} failed", name, e);
            result = error("tool_failed");
        }
        String json = mapper.writeValueAsString(result);
        return json.length() <= MAX_RESULT_CHARS ? json : "{\"error\":\"result_too_large\"}";
    }

    private Map<String, Object> run(String name, String argumentsJson) {
        if (!KNOWN.contains(name)) {
            return error("unknown_tool");
        }
        if (LIST_MY_ACTIVE_ORDERS.equals(name)) {
            return activeOrders();
        }
        OrderFacts facts = facts(argumentsJson);
        if (facts == null) {
            return error("order_not_found");
        }
        return switch (name) {
            case GET_ORDER -> {
                scopedOrderRead |= facts.order().id().equals(scopedOrderId);
                yield order(facts);
            }
            case GET_RIDER_LOCATION -> rider(facts);
            case GET_ETA -> eta(facts);
            case GET_DISPATCH_HISTORY -> history(facts);
            default -> delay(facts);
        };
    }

    /** The facts of the requested order, or null when it does not exist or the caller may not read it (same answer for both). */
    private OrderFacts facts(String argumentsJson) {
        JsonNode args = argumentsJson == null || argumentsJson.isBlank() ? null : mapper.readTree(argumentsJson);
        UUID id = scopedOrderId;
        if (args != null && args.isObject() && args.hasNonNull("order_id")) {
            id = UUID.fromString(args.get("order_id").asString().trim());
        }
        if (id == null) {
            return null;
        }
        OrderFacts cached = cache.get(id);
        if (cached != null && mayView(actor, cached.order())) {
            return cached;
        }
        OrderView order = orders.find(id).orElse(null);
        if (order == null || !mayView(actor, order)) {
            return null;
        }
        OrderFacts loaded = loader.load(order);
        cache.put(id, loaded);
        return loaded;
    }

    private Map<String, Object> order(OrderFacts f) {
        OrderView o = f.order();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("order_id", o.id().toString());
        m.put("status", o.status().name());
        m.put("payment_status", o.paymentStatus());
        m.put("total", o.total());
        m.put("currency", o.currency());
        m.put("prep_minutes", o.prepMinutes());
        m.put("rider_assigned", f.riderAssigned());
        m.put("now", f.now().toString());
        m.put("placed_at", text(o.placedAt()));
        m.put("paid_at", text(o.paidAt()));
        m.put("accepted_at", text(o.acceptedAt()));
        m.put("ready_at", text(o.readyAt()));
        m.put("assigned_at", text(o.assignedAt()));
        m.put("picked_up_at", text(o.pickedUpAt()));
        m.put("delivered_at", text(o.deliveredAt()));
        m.put("cancelled_at", text(o.cancelledAt()));
        m.put("promised_at", text(o.promisedAt()));
        return m;
    }

    private Map<String, Object> rider(OrderFacts f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("order_id", f.order().id().toString());
        m.put("rider_assigned", f.riderAssigned());
        if (f.riderAssigned()) {
            m.put("online", f.riderOnline());
            m.put("last_seen", text(f.riderLastSeen()));
            m.put("distance_to_drop_m", f.distanceToDropM() == null ? null : Math.round(f.distanceToDropM()));
        }
        return m;
    }

    private Map<String, Object> eta(OrderFacts f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("order_id", f.order().id().toString());
        m.put("available", f.etaSeconds() != null);
        m.put("eta_seconds", f.etaSeconds());
        m.put("eta_minutes", f.etaMinutes());
        m.put("computed_at", f.now().toString());
        return m;
    }

    private Map<String, Object> delay(OrderFacts f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("order_id", f.order().id().toString());
        m.put("is_late", f.verdict().late());
        m.put("primary_reason", f.primary().name());
        m.put("secondary_reason", f.secondary() == null ? null : f.secondary().name());
        m.put("evidence", f.verdict().evidence());
        return m;
    }

    private Map<String, Object> history(OrderFacts f) {
        AskReads.DispatchHistory h = reads.dispatchHistory(f.order().id());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("order_id", f.order().id().toString());
        List<Map<String, Object>> offers = new ArrayList<>();
        for (AskReads.OfferRow o : h.offers()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("attempt", o.attempt());
            row.put("status", o.status());
            row.put("created_at", text(o.createdAt()));
            row.put("expires_at", text(o.expiresAt()));
            offers.add(row);
        }
        m.put("offers", offers);
        if (h.assignment() != null) {
            m.put(
                    "assignment",
                    Map.of(
                            "status",
                            h.assignment().status(),
                            "assigned_at",
                            text(h.assignment().assignedAt())));
        } else {
            m.put("assignment", null);
        }
        if (h.job() != null) {
            Map<String, Object> job = new LinkedHashMap<>();
            job.put("status", h.job().status());
            job.put("last_result", h.job().lastResult());
            job.put("attempts", h.job().attempts());
            m.put("dispatch_job", job);
        } else {
            m.put("dispatch_job", null);
        }
        return m;
    }

    private Map<String, Object> activeOrders() {
        List<Map<String, Object>> list = new ArrayList<>();
        if (actor.id() != null && !actor.isAdmin()) {
            for (AskReads.ActiveOrder o : reads.activeOrders(actor.id())) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("order_id", o.id().toString());
                row.put("status", o.status());
                row.put("placed_at", text(o.placedAt()));
                list.add(row);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orders", list);
        return m;
    }

    private static Map<String, Object> error(String code) {
        return Map.of("error", code);
    }

    private static String text(Instant t) {
        return t == null ? null : t.toString();
    }

    /** The tools array of a chat-completions request. */
    static ArrayNode definitions(JsonMapper mapper) {
        ArrayNode tools = mapper.createArrayNode();
        tools.add(tool(
                mapper,
                GET_ORDER,
                "Status, payment status and timestamps of the customer's order. Call this first for any question about an order.",
                true));
        tools.add(tool(
                mapper,
                GET_RIDER_LOCATION,
                "Whether a rider is assigned, if the rider is online, when they were last seen and how far they are from the drop-off.",
                true));
        tools.add(tool(
                mapper, GET_ETA, "Estimated minutes until delivery; unavailable when it cannot be computed.", true));
        tools.add(tool(
                mapper,
                GET_DISPATCH_HISTORY,
                "Rider offers made for the order (status, times), the assignment and the dispatch job result.",
                true));
        tools.add(tool(
                mapper,
                CLASSIFY_DELAY,
                "Whether the order is late and the classified reason (primary_reason, secondary_reason) with evidence.",
                true));
        tools.add(tool(mapper, LIST_MY_ACTIVE_ORDERS, "The caller's unfinished orders with their status.", false));
        return tools;
    }

    private static ObjectNode tool(JsonMapper mapper, String name, String description, boolean orderParam) {
        ObjectNode tool = mapper.createObjectNode();
        tool.put("type", "function");
        ObjectNode fn = tool.putObject("function");
        fn.put("name", name);
        fn.put("description", description);
        // Gemini rejects an object schema with empty properties, so a tool without arguments has no "parameters".
        if (orderParam) {
            ObjectNode params = fn.putObject("parameters");
            params.put("type", "object");
            ObjectNode id = params.putObject("properties").putObject("order_id");
            id.put("type", "string");
            id.put("description", "The order id (UUID). Optional: defaults to the order the customer is asking about.");
        }
        return tool;
    }
}
