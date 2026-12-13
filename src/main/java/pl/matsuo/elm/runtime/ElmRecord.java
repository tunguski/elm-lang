package pl.matsuo.elm.runtime;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** An immutable Elm record. Functional update returns a new record. */
public final class ElmRecord {

  private final Map<String, Object> fields;

  public ElmRecord(Map<String, Object> fields) {
    // Defensive copy keeps the record immutable and gives stable iteration order.
    this.fields = new LinkedHashMap<>(fields);
  }

  private ElmRecord(LinkedHashMap<String, Object> owned, boolean trusted) {
    this.fields = owned;
  }

  /** Wraps an already-freshly-allocated map owned exclusively by the caller (no defensive copy). */
  public static ElmRecord fromOwned(LinkedHashMap<String, Object> owned) {
    return new ElmRecord(owned, true);
  }

  public Object get(String name) {
    return fields.get(name);
  }

  public boolean has(String name) {
    return fields.containsKey(name);
  }

  public Map<String, Object> fields() {
    return fields;
  }

  /** Returns a copy with {@code name} set to {@code value}. */
  public ElmRecord with(String name, Object value) {
    LinkedHashMap<String, Object> copy = new LinkedHashMap<>(fields);
    copy.put(name, value);
    return new ElmRecord(copy, true);
  }

  /** Returns a copy with all the given updates applied. */
  public ElmRecord withAll(Map<String, Object> updates) {
    LinkedHashMap<String, Object> copy = new LinkedHashMap<>(fields);
    copy.putAll(updates);
    return new ElmRecord(copy, true);
  }

  /** Returns a copy with parallel name/value arrays applied directly (no intermediate update map). */
  public ElmRecord withAll(String[] names, Object[] values) {
    LinkedHashMap<String, Object> copy = new LinkedHashMap<>(fields);
    for (int i = 0; i < names.length; i++) {
      copy.put(names[i], values[i]);
    }
    return new ElmRecord(copy, true);
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof ElmRecord r && fields.equals(r.fields);
  }

  @Override
  public int hashCode() {
    return fields.hashCode();
  }

  @Override
  public String toString() {
    return fields.entrySet().stream()
        .map(e -> e.getKey() + " = " + e.getValue())
        .collect(Collectors.joining(", ", "{ ", " }"));
  }
}
