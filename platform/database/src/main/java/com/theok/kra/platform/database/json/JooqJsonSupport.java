package com.theok.kra.platform.database.json;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.util.function.Function;
import org.jooq.Converter;
import org.jooq.ConverterProvider;
import org.jooq.JSON;
import org.jooq.JSONB;
import org.jooq.exception.DataTypeException;
import org.jooq.impl.AbstractConverter;
import org.jooq.impl.DefaultConverterProvider;

/** Shared Jackson 2 configuration for generated jOOQ values, payment JSON, and Temporal. */
public final class JooqJsonSupport {
  private JooqJsonSupport() {}

  public static ObjectMapper objectMapper() {
    return JsonMapper.builder().addModule(new JavaTimeModule()).addModule(jacksonModule()).build();
  }

  public static SimpleModule jacksonModule() {
    var module = new SimpleModule("jooq-json");
    module.addSerializer(JSON.class, new JooqJsonSerializer());
    module.addSerializer(JSONB.class, new JooqJsonSerializer());
    module.addDeserializer(JSON.class, new JsonDeserializer<>(JSON::json));
    module.addDeserializer(JSONB.class, new JsonDeserializer<>(JSONB::jsonb));
    return module;
  }

  private static JsonNode readNode(ObjectMapper mapper, String json) {
    try {
      return mapper.readTree(json);
    } catch (JsonProcessingException exception) {
      throw new DataTypeException("Cannot deserialize jOOQ JSON value", exception);
    }
  }

  private static String writeNode(ObjectMapper mapper, JsonNode node) {
    try {
      return mapper.writeValueAsString(node);
    } catch (JsonProcessingException exception) {
      throw new DataTypeException("Cannot serialize jOOQ JSON value", exception);
    }
  }

  public static final class JooqJsonConverterProvider implements ConverterProvider {
    private final ObjectMapper mapper;
    private final ConverterProvider delegate = new DefaultConverterProvider();

    public JooqJsonConverterProvider(ObjectMapper mapper) {
      this.mapper = mapper;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T, U> Converter<T, U> provide(Class<T> sourceType, Class<U> userType) {
      Converter<?, ?> converter =
          sourceType == JSON.class && userType == JsonNode.class
              ? new JsonToNodeConverter(mapper)
              : sourceType == JSONB.class && userType == JsonNode.class
                  ? new JsonbToNodeConverter(mapper)
                  : delegate.provide(sourceType, userType);
      if (converter == null) {
        throw new IllegalArgumentException(
            "No jOOQ converter available from %s to %s"
                .formatted(sourceType.getName(), userType.getName()));
      }
      return (Converter<T, U>) converter;
    }
  }

  private static final class JsonToNodeConverter extends AbstractConverter<JSON, JsonNode> {
    private final ObjectMapper mapper;

    private JsonToNodeConverter(ObjectMapper mapper) {
      super(JSON.class, JsonNode.class);
      this.mapper = mapper;
    }

    @Override
    public JsonNode from(JSON databaseObject) {
      return databaseObject == null ? null : readNode(mapper, databaseObject.data());
    }

    @Override
    public JSON to(JsonNode userObject) {
      return userObject == null ? null : JSON.json(writeNode(mapper, userObject));
    }
  }

  private static final class JsonbToNodeConverter extends AbstractConverter<JSONB, JsonNode> {
    private final ObjectMapper mapper;

    private JsonbToNodeConverter(ObjectMapper mapper) {
      super(JSONB.class, JsonNode.class);
      this.mapper = mapper;
    }

    @Override
    public JsonNode from(JSONB databaseObject) {
      return databaseObject == null ? null : readNode(mapper, databaseObject.data());
    }

    @Override
    public JSONB to(JsonNode userObject) {
      return userObject == null ? null : JSONB.jsonb(writeNode(mapper, userObject));
    }
  }

  private static final class JooqJsonSerializer extends JsonSerializer<Object> {
    @Override
    public void serialize(Object value, JsonGenerator generator, SerializerProvider provider)
        throws IOException {
      var rawJson =
          switch (value) {
            case JSON json -> json.data();
            case JSONB jsonb -> jsonb.data();
            default ->
                throw new DataTypeException(
                    "Unsupported jOOQ JSON type: " + value.getClass().getName());
          };
      generator.writeRawValue(rawJson);
    }
  }

  private static final class JsonDeserializer<T> extends StdDeserializer<T> {
    private final Function<String, T> wrap;

    private JsonDeserializer(Function<String, T> wrap) {
      super(Object.class);
      this.wrap = wrap;
    }

    @Override
    public T deserialize(JsonParser parser, DeserializationContext context) throws IOException {
      return wrap.apply(parser.getCodec().readTree(parser).toString());
    }
  }
}
