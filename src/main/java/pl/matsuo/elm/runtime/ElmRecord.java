package pl.matsuo.elm.runtime;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An immutable Elm record backed by an interned hidden-class {@link Shape} (canonical sorted field
 * names) and a compact {@code Object[]} slot array (~48 B vs ~200+ B for a {@code LinkedHashMap}).
 * Functional updates copy only the value array; Truffle {@code Access}/{@code RecordUpdate} nodes
 * inline-cache {@code (shape, slot)} for single-load field reads.
 */
public final class ElmRecord {

  /** Interned hidden class mapping canonical sorted field names to dense slot indices. */
  public static final class Shape {
    private static final ConcurrentHashMap<ShapeKey, Shape> INTERN = new ConcurrentHashMap<>();
    public static final Shape EMPTY = ofSorted(new String[0]);

    private record ShapeKey(String[] names, int hash) {
      @Override
      public boolean equals(Object o) {
        return o instanceof ShapeKey k && hash == k.hash && Arrays.equals(names, k.names);
      }

      @Override
      public int hashCode() {
        return hash;
      }
    }

    final String[] names;
    private volatile Map<String, Integer> lookupMap;

    private Shape(String[] names) {
      this.names = names;
    }

    /** Interns a shape preserving the given field order. */
    public static Shape of(String[] orderedNames) {
      int h = Arrays.hashCode(orderedNames);
      ShapeKey key = new ShapeKey(orderedNames, h);
      Shape existing = INTERN.get(key);
      if (existing != null) {
        return existing;
      }
      String[] copy = orderedNames.clone();
      for (int i = 0; i < copy.length; i++) {
        copy[i] = copy[i].intern();
      }
      Shape fresh = new Shape(copy);
      Shape prev = INTERN.putIfAbsent(new ShapeKey(copy, h), fresh);
      return prev != null ? prev : fresh;
    }

    /** Backwards-compatible alias for {@link #of(String[])}. */
    public static Shape ofSorted(String[] names) {
      return of(names);
    }

    public int size() {
      return names.length;
    }

    public String nameAt(int slot) {
      return names[slot];
    }

    /** Returns the slot index of {@code name}, or {@code -1} if absent. */
    public int slotOf(String name) {
      String[] ns = this.names;
      int len = ns.length;
      if (len <= 8) {
        for (int i = 0; i < len; i++) {
          if (ns[i] == name || ns[i].equals(name)) {
            return i;
          }
        }
        return -1;
      }
      Map<String, Integer> map = this.lookupMap;
      if (map == null) {
        Map<String, Integer> m = new java.util.HashMap<>(len * 2);
        for (int i = 0; i < len; i++) {
          m.put(ns[i], i);
        }
        this.lookupMap = map = m;
      }
      Integer idx = map.get(name);
      return idx == null ? -1 : idx;
    }

    /** Returns a shape containing all names in {@code this} plus {@code extra} appended. */
    Shape withField(String extra) {
      int len = names.length;
      String[] next = Arrays.copyOf(names, len + 1);
      next[len] = extra.intern();
      return of(next);
    }
  }

  /** Compiled literal layout: interned {@link Shape} plus source-index → slot-index mapping. */
  public record Layout(Shape shape, int[] slots) {
    public static Layout forNames(String[] sourceNames) {
      int n = sourceNames.length;
      if (n == 0) {
        return new Layout(Shape.EMPTY, new int[0]);
      }
      Shape shape = Shape.of(sourceNames);
      int[] slots = new int[n];
      for (int i = 0; i < n; i++) {
        slots[i] = i;
      }
      return new Layout(shape, slots);
    }
  }

  private final Shape shape;
  private final Object[] values;

  private ElmRecord(Shape shape, Object[] values) {
    this.shape = shape;
    this.values = values;
  }

  public ElmRecord(Map<String, Object> fields) {
    int n = fields.size();
    if (n == 0) {
      this.shape = Shape.EMPTY;
      this.values = new Object[0];
      return;
    }
    String[] names = new String[n];
    Object[] vals = new Object[n];
    int i = 0;
    for (Map.Entry<String, Object> e : fields.entrySet()) {
      names[i] = e.getKey();
      vals[i] = e.getValue();
      i++;
    }
    this.shape = Shape.of(names);
    this.values = vals;
  }

  /** Zero-copy factory for a freshly-allocated slot array matching {@code shape}. */
  public static ElmRecord of(Shape shape, Object[] ownedValues) {
    return new ElmRecord(shape, ownedValues);
  }

  /** Wraps a freshly-allocated map (retained for callers building maps dynamically). */
  public static ElmRecord fromOwned(LinkedHashMap<String, Object> owned) {
    return new ElmRecord(owned);
  }

  public Shape shape() {
    return shape;
  }

  public int size() {
    return values.length;
  }

  public String fieldNameAt(int slot) {
    return shape.names[slot];
  }

  public Object getAt(int slot) {
    return values[slot];
  }

  public Object get(String name) {
    int slot = shape.slotOf(name);
    return slot >= 0 ? values[slot] : null;
  }

  public boolean has(String name) {
    return shape.slotOf(name) >= 0;
  }

  /** Returns a copy with slot {@code slot} replaced by {@code value} (O(N) array copy, zero hashing). */
  public ElmRecord withAt(int slot, Object value) {
    Object[] copy = values.clone();
    copy[slot] = value;
    return new ElmRecord(shape, copy);
  }

  /** Returns a copy with all {@code slots[i]} replaced by {@code newValues[i]}. */
  public ElmRecord withSlots(int[] slots, Object[] newValues) {
    Object[] copy = values.clone();
    for (int i = 0; i < slots.length; i++) {
      copy[slots[i]] = newValues[i];
    }
    return new ElmRecord(shape, copy);
  }

  /** Returns a copy with {@code name} set to {@code value}. */
  public ElmRecord with(String name, Object value) {
    int slot = shape.slotOf(name);
    if (slot >= 0) {
      return withAt(slot, value);
    }
    Shape nextShape = shape.withField(name);
    Object[] nextVals = new Object[nextShape.size()];
    int insertAt = nextShape.slotOf(name);
    System.arraycopy(values, 0, nextVals, 0, insertAt);
    nextVals[insertAt] = value;
    System.arraycopy(values, insertAt, nextVals, insertAt + 1, values.length - insertAt);
    return new ElmRecord(nextShape, nextVals);
  }

  /** Returns a copy with all the given updates applied. */
  public ElmRecord withAll(Map<String, Object> updates) {
    Object[] copy = values.clone();
    boolean allPresent = true;
    for (Map.Entry<String, Object> e : updates.entrySet()) {
      int slot = shape.slotOf(e.getKey());
      if (slot >= 0) {
        copy[slot] = e.getValue();
      } else {
        allPresent = false;
      }
    }
    if (allPresent) {
      return new ElmRecord(shape, copy);
    }
    LinkedHashMap<String, Object> map = new LinkedHashMap<>(fields());
    map.putAll(updates);
    return new ElmRecord(map);
  }

  /** Returns a copy with parallel name/value arrays applied directly (no intermediate update map). */
  public ElmRecord withAll(String[] names, Object[] newValues) {
    Object[] copy = values.clone();
    boolean allPresent = true;
    for (int i = 0; i < names.length; i++) {
      int slot = shape.slotOf(names[i]);
      if (slot >= 0) {
        copy[slot] = newValues[i];
      } else {
        allPresent = false;
      }
    }
    if (allPresent) {
      return new ElmRecord(shape, copy);
    }
    LinkedHashMap<String, Object> map = new LinkedHashMap<>(fields());
    for (int i = 0; i < names.length; i++) {
      map.put(names[i], newValues[i]);
    }
    return new ElmRecord(map);
  }

  /** Lightweight read-only {@link Map} view backed directly by this record's shape and slot array. */
  public Map<String, Object> fields() {
    return new AbstractMap<>() {
      @Override
      public int size() {
        return values.length;
      }

      @Override
      public Object get(Object key) {
        return key instanceof String s ? ElmRecord.this.get(s) : null;
      }

      @Override
      public boolean containsKey(Object key) {
        return key instanceof String s && ElmRecord.this.has(s);
      }

      @Override
      public Set<Entry<String, Object>> entrySet() {
        return new AbstractSet<>() {
          @Override
          public int size() {
            return values.length;
          }

          @Override
          public Iterator<Entry<String, Object>> iterator() {
            return new Iterator<>() {
              int idx = 0;

              @Override
              public boolean hasNext() {
                return idx < values.length;
              }

              @Override
              public Entry<String, Object> next() {
                if (idx >= values.length) {
                  throw new NoSuchElementException();
                }
                int i = idx++;
                return new SimpleImmutableEntry<>(shape.names[i], values[i]);
              }
            };
          }
        };
      }
    };
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof ElmRecord r) || values.length != r.values.length) return false;
    if (shape == r.shape) {
      for (int i = 0; i < values.length; i++) {
        if (!Objects.equals(values[i], r.values[i])) return false;
      }
      return true;
    }
    for (int i = 0; i < values.length; i++) {
      int slot = r.shape.slotOf(shape.names[i]);
      if (slot < 0 || !Objects.equals(values[i], r.values[slot])) return false;
    }
    return true;
  }

  @Override
  public int hashCode() {
    int h = 0;
    for (int i = 0; i < values.length; i++) {
      h += shape.names[i].hashCode() ^ Objects.hashCode(values[i]);
    }
    return h;
  }

  @Override
  public String toString() {
    if (values.length == 0) return "{}";
    StringBuilder sb = new StringBuilder("{ ");
    for (int i = 0; i < values.length; i++) {
      if (i > 0) sb.append(", ");
      sb.append(shape.names[i]).append(" = ").append(values[i]);
    }
    return sb.append(" }").toString();
  }
}
