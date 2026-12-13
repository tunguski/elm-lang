package pl.matsuo.elm.runtime;

import java.util.Arrays;
import java.util.Objects;

/**
 * An Elm tuple ({@code (a, b)}, {@code (a, b, c)}, or larger). 2- and 3-tuples store their elements
 * in flat fields (1 heap object instead of wrapper + {@code Object[]}); larger tuples spill into an
 * {@code extra} array.
 */
public final class ElmTuple {

  private final int size;
  private final Object a;
  private final Object b;
  private final Object c;
  private final Object[] extra;

  private ElmTuple(int size, Object a, Object b, Object c, Object[] extra) {
    this.size = size;
    this.a = a;
    this.b = b;
    this.c = c;
    this.extra = extra;
  }

  public static ElmTuple pair(Object a, Object b) {
    return new ElmTuple(2, a, b, null, null);
  }

  public static ElmTuple triple(Object a, Object b, Object c) {
    return new ElmTuple(3, a, b, c, null);
  }

  public ElmTuple(Object[] values) {
    this.size = values.length;
    if (size <= 3) {
      this.a = size > 0 ? values[0] : null;
      this.b = size > 1 ? values[1] : null;
      this.c = size > 2 ? values[2] : null;
      this.extra = null;
    } else {
      this.a = values[0];
      this.b = values[1];
      this.c = values[2];
      this.extra = Arrays.copyOfRange(values, 3, size);
    }
  }

  public int size() {
    return size;
  }

  public Object get(int i) {
    return switch (i) {
      case 0 -> a;
      case 1 -> b;
      case 2 -> c;
      default -> extra[i - 3];
    };
  }

  public Object[] values() {
    return switch (size) {
      case 2 -> new Object[] {a, b};
      case 3 -> new Object[] {a, b, c};
      case 1 -> new Object[] {a};
      case 0 -> new Object[0];
      default -> {
        Object[] out = new Object[size];
        out[0] = a;
        out[1] = b;
        out[2] = c;
        System.arraycopy(extra, 0, out, 3, extra.length);
        yield out;
      }
    };
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof ElmTuple t) || size != t.size) return false;
    if (size >= 1 && !Objects.deepEquals(a, t.a)) return false;
    if (size >= 2 && !Objects.deepEquals(b, t.b)) return false;
    if (size >= 3 && !Objects.deepEquals(c, t.c)) return false;
    return extra == null || Arrays.deepEquals(extra, t.extra);
  }

  @Override
  public int hashCode() {
    int h = 1;
    if (size >= 1) h = 31 * h + Objects.hashCode(a);
    if (size >= 2) h = 31 * h + Objects.hashCode(b);
    if (size >= 3) h = 31 * h + Objects.hashCode(c);
    if (extra != null) {
      for (Object x : extra) h = 31 * h + Objects.hashCode(x);
    }
    return h;
  }

  @Override
  public String toString() {
    if (size == 2) return "(" + a + ", " + b + ")";
    if (size == 3) return "(" + a + ", " + b + ", " + c + ")";
    if (size == 0) return "()";
    StringBuilder sb = new StringBuilder("(");
    for (int i = 0; i < size; i++) {
      if (i > 0) sb.append(", ");
      sb.append(get(i));
    }
    return sb.append(')').toString();
  }
}
