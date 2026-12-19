package com.asaa.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class JsonTest {

    @Test
    void parsesEveryJsonType() {
        Object v = Json.parse(" {\"a\": [1, -2.5, true, false, null], \"s\": \"x\\\"y\\\\z\\n\\u00e9\", \"o\": {}} ");
        Map<?, ?> m = (Map<?, ?>) v;
        assertEquals(List.of(1L, new BigDecimal("-2.5"), true, false), ((List<?>) m.get("a")).subList(0, 4));
        assertEquals(null, ((List<?>) m.get("a")).get(4));
        assertEquals("x\"y\\z\né", m.get("s"));
        assertEquals(Map.of(), m.get("o"));
    }

    @Test
    void writesWhatItReads() {
        String text = "{\"k\":[1,\"two\",{\"t\":true}],\"e\":\"tab\\tquote\\\"\",\"n\":null}";
        assertEquals(text, Json.write(Json.parse(text), -1));
        assertEquals("{\n  \"a\": [\n    1\n  ]\n}", Json.write(Json.parse("{\"a\":[1]}"), 2));
        assertEquals("\"\\u0001\"", Json.write("\u0001", -1));
    }

    @Test
    void rejectsMalformedJson() {
        for (String bad : List.of("", "{", "[1,]x", "{\"a\" 1}", "\"open", "tru", "{} {}", "[1 2]")) {
            assertThrows(IllegalArgumentException.class, () -> Json.parse(bad), bad);
        }
    }
}
