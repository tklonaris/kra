package com.theok.kra.platform.database.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.theok.kra.platform.database.json.JooqJsonSupport.JooqJsonConverterProvider;
import org.jooq.Converter;
import org.jooq.JSON;
import org.jooq.JSONB;
import org.junit.jupiter.api.Test;

class JooqJsonSupportTest {
  private final JsonNode node = JsonNodeFactory.instance.objectNode().put("name", "voucher");

  @Test
  void convertsJsonbToAndFromJsonNode() {
    Converter<JSONB, JsonNode> converter =
        new JooqJsonConverterProvider(JooqJsonSupport.objectMapper())
            .provide(JSONB.class, JsonNode.class);
    assertEquals(node, converter.from(JSONB.jsonb("{\"name\":\"voucher\"}")));
    assertEquals("{\"name\":\"voucher\"}", converter.to(node).data());
    assertNull(converter.from(null));
    assertNull(converter.to(null));
  }

  @Test
  void serializesJooqJsonAsStructuredJson() throws Exception {
    var mapper = JooqJsonSupport.objectMapper();
    assertEquals(
        "{\"name\":\"voucher\"}", mapper.writeValueAsString(JSON.json("{\"name\":\"voucher\"}")));
    assertEquals(
        "{\"name\":\"voucher\"}", mapper.writeValueAsString(JSONB.jsonb("{\"name\":\"voucher\"}")));
  }
}
