package pl.matsuo.elm.types;

import java.util.List;
import java.util.Map;

/**
 * Inference-time types (distinct from the surface {@link pl.matsuo.elm.ast.Type}). Type variables
 * are mutable union-find cells with a binding {@code link}, a {@code level} for let-generalization,
 * and an optional {@link Constraint} modelling Elm's built-in constrained type variables.
 */
public sealed interface Ty permits Ty.Var, Ty.Arrow, Ty.Con, Ty.Tuple, Ty.Record, Ty.Unit {

  /** Elm's special constrained type variables. */
  enum Constraint {
    NONE,
    NUMBER, // Int | Float
    COMPARABLE, // Int, Float, Char, String, lists/tuples thereof
    APPENDABLE, // String | List a
    COMPAPPEND // comparable AND appendable (String, List comparable)
  }

  /** A unification variable. Mutable: {@code link} is set when the variable is bound. */
  final class Var implements Ty {
    // Thread-local chunked ID allocator: avoids per-Var AtomicInteger LOCK XADD contention across
    // parallel builds while guaranteeing globally unique IDs across all threads.
    private static final int CHUNK = 1024;
    private static final java.util.concurrent.atomic.AtomicInteger CHUNK_COUNTER =
        new java.util.concurrent.atomic.AtomicInteger();
    private static final ThreadLocal<int[]> LOCAL_IDS =
        ThreadLocal.withInitial(() -> new int[] {0, 0});

    private static int nextId() {
      int[] range = LOCAL_IDS.get();
      if (range[0] >= range[1]) {
        int base = CHUNK_COUNTER.getAndAdd(CHUNK);
        range[0] = base;
        range[1] = base + CHUNK;
      }
      return range[0]++;
    }

    public final int id = nextId();
    public int level;
    public Constraint constraint;
    public Ty link; // null while unbound

    public Var(int level, Constraint constraint) {
      this.level = level;
      this.constraint = constraint;
    }
  }

  record Arrow(Ty from, Ty to) implements Ty {}

  /** A type constructor application, e.g. {@code Int}, {@code List a}, {@code Maybe Int}. */
  record Con(String name, List<Ty> args) implements Ty {
    public Con(String name) {
      this(name, List.of());
    }
  }

  record Tuple(List<Ty> items) implements Ty {}

  /**
   * A record type. {@code tail} is {@code null} for a closed record, or a {@link Var} for an open
   * one ({@code { tail | fields }}), enabling row-polymorphic access/update.
   */
  record Record(Map<String, Ty> fields, Ty tail) implements Ty {}

  record Unit() implements Ty {}

  // --- convenience constructors -----------------------------------------

  Ty UNIT = new Unit();
  Ty INT = new Con("Int");
  Ty FLOAT = new Con("Float");
  Ty BOOL = new Con("Bool");
  Ty STRING = new Con("String");
  Ty CHAR = new Con("Char");

  static Ty list(Ty elem) {
    return new Con("List", List.of(elem));
  }

  static Ty maybe(Ty a) {
    return new Con("Maybe", List.of(a));
  }
}
