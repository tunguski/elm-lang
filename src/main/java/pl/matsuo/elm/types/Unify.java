package pl.matsuo.elm.types;

import static pl.matsuo.elm.types.Types.prune;

import java.util.LinkedHashMap;
import java.util.Map;
import pl.matsuo.elm.error.ElmTypeError;
import pl.matsuo.elm.types.Ty.Constraint;

/** Unification with occurs check, level adjustment, constrained variables and row-polymorphic
 * records. Mutates variables in place. */
public final class Unify {

  private Unify() {}

  /** Unifies two types, guarding against pathological deep recursion (reported as a type error
   * rather than a {@link StackOverflowError}). */
  public static void unify(Ty a0, Ty b0) {
    unify0(a0, b0, 0);
  }

  private static void unify0(Ty a0, Ty b0, int depth) {
    if (depth > 400) {
      throw new ElmTypeError("Type is too complex to unify");
    }
    Ty a = prune(a0);
    Ty b = prune(b0);
    if (a == b) {
      return;
    }
    if (a instanceof Ty.Var va) {
      bind(va, b);
      return;
    }
    if (b instanceof Ty.Var vb) {
      bind(vb, a);
      return;
    }
    if (a instanceof Ty.Arrow aa && b instanceof Ty.Arrow bb) {
      unify0(aa.from(), bb.from(), depth + 1);
      unify0(aa.to(), bb.to(), depth + 1);
      return;
    }
    if (a instanceof Ty.Con ca && b instanceof Ty.Con cb) {
      if (!ca.name().equals(cb.name()) || ca.args().size() != cb.args().size()) {
        throw mismatch(a, b);
      }
      for (int i = 0, n = ca.args().size(); i < n; i++) {
        unify0(ca.args().get(i), cb.args().get(i), depth + 1);
      }
      return;
    }
    if (a instanceof Ty.Tuple ta && b instanceof Ty.Tuple tb) {
      if (ta.items().size() != tb.items().size()) {
        throw mismatch(a, b);
      }
      for (int i = 0, n = ta.items().size(); i < n; i++) {
        unify0(ta.items().get(i), tb.items().get(i), depth + 1);
      }
      return;
    }
    if (a instanceof Ty.Unit && b instanceof Ty.Unit) {
      return;
    }
    if (a instanceof Ty.Record ra && b instanceof Ty.Record rb) {
      unifyRecords(ra, rb, depth + 1);
      return;
    }
    throw mismatch(a, b);
  }

  private static void bind(Ty.Var v, Ty t) {
    if (t instanceof Ty.Var other) {
      if (other == v) {
        return;
      }
      // Propagate the combined constraint onto the surviving variable.
      other.constraint = combine(v.constraint, other.constraint, v, t);
      other.level = Math.min(other.level, v.level);
      v.link = other;
      return;
    }
    if (occursAndAdjust(v, t, v.level)) {
      throw new ElmTypeError("Infinite type: " + Types.show(v) + " occurs in " + Types.show(t));
    }
    if (v.constraint != Constraint.NONE) {
      checkConstraint(v.constraint, t);
    }
    v.link = t;
  }

  // --- constraints -------------------------------------------------------

  private static Constraint combine(Constraint x, Constraint y, Ty a, Ty b) {
    if (x == y || y == Constraint.NONE) {
      return x;
    }
    if (x == Constraint.NONE) {
      return y;
    }
    // number is the most specific of {number, comparable}; comparable+appendable = compappend.
    if (isOneOf(x, y, Constraint.NUMBER, Constraint.COMPARABLE)) {
      return Constraint.NUMBER;
    }
    if (isOneOf(x, y, Constraint.COMPARABLE, Constraint.APPENDABLE)) {
      return Constraint.COMPAPPEND;
    }
    if (isOneOf(x, y, Constraint.COMPARABLE, Constraint.COMPAPPEND)
        || isOneOf(x, y, Constraint.APPENDABLE, Constraint.COMPAPPEND)) {
      return Constraint.COMPAPPEND;
    }
    throw new ElmTypeError(
        "Cannot unify constrained variables " + Types.show(a) + " and " + Types.show(b));
  }

  private static boolean isOneOf(Constraint x, Constraint y, Constraint p, Constraint q) {
    return (x == p && y == q) || (x == q && y == p);
  }

  private static void checkConstraint(Constraint c, Ty t) {
    String name = t instanceof Ty.Con con ? con.name() : null;
    boolean ok =
        switch (c) {
          case NONE -> true;
          case NUMBER -> "Int".equals(name) || "Float".equals(name);
          case COMPARABLE ->
              "Int".equals(name) || "Float".equals(name) || "Char".equals(name)
                  || "String".equals(name) || "List".equals(name) || t instanceof Ty.Tuple;
          case APPENDABLE -> "String".equals(name) || "List".equals(name);
          case COMPAPPEND -> "String".equals(name) || "List".equals(name);
        };
    if (!ok) {
      throw new ElmTypeError(
          Types.show(t) + " does not satisfy the '" + c.name().toLowerCase() + "' constraint");
    }
  }

  // --- records -----------------------------------------------------------

  private static void unifyRecords(Ty.Record a, Ty.Record b, int depth) {
    Map<String, Ty> onlyA = null;
    Map<String, Ty> onlyB = null;
    for (var e : a.fields().entrySet()) {
      Ty other = b.fields().get(e.getKey());
      if (other != null) {
        unify0(e.getValue(), other, depth);
      } else {
        if (onlyA == null) onlyA = new LinkedHashMap<>();
        onlyA.put(e.getKey(), e.getValue());
      }
    }
    for (var e : b.fields().entrySet()) {
      if (!a.fields().containsKey(e.getKey())) {
        if (onlyB == null) onlyB = new LinkedHashMap<>();
        onlyB.put(e.getKey(), e.getValue());
      }
    }
    boolean aClosed = a.tail() == null;
    boolean bClosed = b.tail() == null;
    boolean hasOnlyA = onlyA != null && !onlyA.isEmpty();
    boolean hasOnlyB = onlyB != null && !onlyB.isEmpty();

    if (aClosed && bClosed) {
      if (hasOnlyA || hasOnlyB) {
        throw recordMismatch(a, b, hasOnlyA ? onlyA : Map.of(), hasOnlyB ? onlyB : Map.of());
      }
      return;
    }
    if (aClosed) {
      // b is open; it cannot require fields a (closed) lacks, and its tail is exactly a's remainder.
      if (hasOnlyB) {
        throw recordMismatch(a, b, hasOnlyA ? onlyA : Map.of(), onlyB);
      }
      unify0(b.tail(), new Ty.Record(hasOnlyA ? onlyA : Map.of(), null), depth);
      return;
    }
    if (bClosed) {
      if (hasOnlyA) {
        throw recordMismatch(a, b, onlyA, hasOnlyB ? onlyB : Map.of());
      }
      unify0(a.tail(), new Ty.Record(hasOnlyB ? onlyB : Map.of(), null), depth);
      return;
    }
    // Both open: if they share the same row variable, the surplus fields are irreconcilable.
    if (prune(a.tail()) == prune(b.tail())) {
      if (!hasOnlyA && !hasOnlyB) {
        return;
      }
      throw recordMismatch(a, b, hasOnlyA ? onlyA : Map.of(), hasOnlyB ? onlyB : Map.of());
    }
    int restLevel = Math.min(levelOf(a.tail()), levelOf(b.tail()));
    Ty rest = new Ty.Var(restLevel, Constraint.NONE);
    unify0(a.tail(), hasOnlyB ? new Ty.Record(onlyB, rest) : rest, depth);
    unify0(b.tail(), hasOnlyA ? new Ty.Record(onlyA, rest) : rest, depth);
  }

  /** The level of a row tail (a variable after pruning); a non-variable tail can't constrain the
   * fresh row variable's level, so it contributes no upper bound. */
  private static int levelOf(Ty tail) {
    return prune(tail) instanceof Ty.Var v ? v.level : Integer.MAX_VALUE;
  }

  // --- helpers -----------------------------------------------------------

  /** Single-pass occurs check + level adjustment (no Streams/lambdas). */
  private static boolean occursAndAdjust(Ty.Var v, Ty t0, int level) {
    Ty t = prune(t0);
    switch (t) {
      case Ty.Var v2 -> {
        if (v2 == v) {
          return true;
        }
        if (v2.level > level) {
          v2.level = level;
        }
        return false;
      }
      case Ty.Arrow a -> {
        return occursAndAdjust(v, a.from(), level) || occursAndAdjust(v, a.to(), level);
      }
      case Ty.Con c -> {
        java.util.List<Ty> args = c.args();
        for (int i = 0, n = args.size(); i < n; i++) {
          if (occursAndAdjust(v, args.get(i), level)) {
            return true;
          }
        }
        return false;
      }
      case Ty.Tuple tup -> {
        java.util.List<Ty> items = tup.items();
        for (int i = 0, n = items.size(); i < n; i++) {
          if (occursAndAdjust(v, items.get(i), level)) {
            return true;
          }
        }
        return false;
      }
      case Ty.Record r -> {
        for (Ty f : r.fields().values()) {
          if (occursAndAdjust(v, f, level)) {
            return true;
          }
        }
        return r.tail() != null && occursAndAdjust(v, r.tail(), level);
      }
      case Ty.Unit ignored -> {
        return false;
      }
    }
  }

  private static ElmTypeError mismatch(Ty a, Ty b) {
    // By convention the first operand is the expected type and the second the one inference found.
    return new ElmTypeError(
        "Type mismatch: expected `" + Types.show(a) + "` but got `" + Types.show(b) + "`.");
  }

  /** A record-specific mismatch that names the differing fields (and suggests a likely typo). */
  private static ElmTypeError recordMismatch(
      Ty.Record a, Ty.Record b, Map<String, Ty> missing, Map<String, Ty> unexpected) {
    StringBuilder sb = new StringBuilder("Record mismatch.");
    if (!unexpected.isEmpty()) {
      sb.append(" Unexpected field(s): ").append(String.join(", ", unexpected.keySet())).append(".");
    }
    if (!missing.isEmpty()) {
      sb.append(" Missing field(s): ").append(String.join(", ", missing.keySet())).append(".");
    }
    sb.append(" Expected `").append(Types.show(a)).append("` but got `").append(Types.show(b)).append("`.");
    // A common case: a single misspelled field. Point at the likely intended name.
    if (unexpected.size() == 1 && !missing.isEmpty()) {
      String typo = unexpected.keySet().iterator().next();
      String suggestion = pl.matsuo.elm.util.Suggest.closest(typo, missing.keySet());
      if (suggestion != null) {
        sb.append(" Did you mean `").append(suggestion).append("`?");
      }
    }
    return new ElmTypeError(sb.toString());
  }
}
