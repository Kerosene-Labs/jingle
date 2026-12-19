package com.kerosenelabs.jingle.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WordingTest {
    @Test
    void sourceNamesBecomeLabels() {
        assertEquals("Unit price", Wording.label("unit_price"));
        assertEquals("Order item", Wording.label("OrderItem"));
        assertEquals("Customer ID", Wording.label("customerId"));
        assertEquals("Order desk", Wording.label("order-desk"));
    }

    @Test
    void singularsMatchTheResourceNamingRules() {
        String[][] pairs = {{"items", "item"}, {"categories", "category"}, {"addresses", "address"}, {"boxes", "box"},
                {"statuses", "status"}, {"houses", "house"}, {"messages", "message"}, {"people", "person"},
                {"order_items", "order item"}, {"analyses", "analysis"}};
        for (var pair : pairs) assertEquals(pair[1], Wording.singular(pair[0]), pair[0]);
        for (String other : new String[]{"health", "news", "reverse", "hello", "address", "status"}) {
            assertNull(Wording.singular(other), other);
        }
    }
}
