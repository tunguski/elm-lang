package pl.matsuo.elm.types;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Core operations on {@link Ty}: pruning, generalization, instantiation and pretty-printing. */
public final class Types {

  private Types() {}

  /** Follows bound variables to the representative type. */
  public static Ty prune(Ty t) {
    if (t instanceof Ty.Var v && v.link != null) {
      v.link = prune(v.link);
      return v.link;
    }
    return t;
  }

  /** Prunes recursively, resolving variables inside arrows, constructors, tuples and records, so the
   *  returned type is fully substituted (used by consumers that inspect a type's structure). */
  public static Ty deepPrune(Ty t) {
    Ty p = prune(t);
    return switch (p) {
      case Ty.Arrow a -> {
        Ty f = deepPrune(a.from());
        Ty to = deepPrune(a.to());
        yield (f == a.from() && to == a.to()) ? a : new Ty.Arrow(f, to);
      }
      case Ty.Con c -> {
        java.util.List<Ty> args = c.args();
        if (args.isEmpty()) {
          yield c;
        }
        int n = args.size();
        java.util.List<Ty> next = null;
        for (int i = 0; i < n; i++) {
          Ty old = args.get(i);
          Ty pruned = deepPrune(old);
          if (next != null) {
            next.add(pruned);
          } else if (pruned != old) {
            next = new ArrayList<>(n);
            for (int j = 0; j < i; j++) next.add(args.get(j));
            next.add(pruned);
          }
        }
        yield next == null ? c : new Ty.Con(c.name(), next);
      }
      case Ty.Tuple tu -> {
        java.util.List<Ty> items = tu.items();
        int n = items.size();
        java.util.List<Ty> next = null;
        for (int i = 0; i < n; i++) {
          Ty old = items.get(i);
          Ty pruned = deepPrune(old);
          if (next != null) {
            next.add(pruned);
          } else if (pruned != old) {
            next = new ArrayList<>(n);
            for (int j = 0; j < i; j++) next.add(items.get(j));
            next.add(pruned);
          }
        }
        yield next == null ? tu : new Ty.Tuple(next);
      }
      case Ty.Record r -> {
        // Flatten the row: a record closed by unification carries a tail Var linked to an empty
        // row rather than a literal null, so follow the chain, gathering every field, and report
        // the record as closed (tail == null) unless the chain ends in an unbound (open) Var.
        Map<String, Ty> fields = new LinkedHashMap<>(r.fields().size() * 2);
        Ty tail = collectRow(r, fields);
        yield new Ty.Record(fields, tail);
      }
      default -> p;
    };
  }

  /** Accumulates a record's fields (deep-pruned), following its tail; returns the open tail Var, or
   *  null if the row is closed. */
  private static Ty collectRow(Ty.Record r, Map<String, Ty> out) {
    for (Map.Entry<String, Ty> e : r.fields().entrySet()) {
      out.putIfAbsent(e.getKey(), deepPrune(e.getValue()));
    }
    if (r.tail() == null) {
      return null;
    }
    Ty t = prune(r.tail());
    if (t instanceof Ty.Record rec) {
      return collectRow(rec, out);
    }
    return t instanceof Ty.Var ? t : null; // an unbound tail is open; anything else closes the row
  }

  // --- generalization / instantiation -----------------------------------

  /** Quantifies every unbound variable whose level is deeper than {@code level}. */
  public static Scheme generalize(Ty type, int level) {
    Set<Ty.Var> vars = collectGeneralizable(type, level, null);
    return vars == null ? Scheme.mono(type) : new Scheme(new ArrayList<>(vars), type);
  }

  private static Set<Ty.Var> collectGeneralizable(Ty type, int level, Set<Ty.Var> acc) {
    Ty t = prune(type);
    switch (t) {
      case Ty.Var v -> {
        if (v.level > level) {
          if (acc == null) acc = new LinkedHashSet<>();
          acc.add(v);
        }
      }
      case Ty.Arrow a -> {
        acc = collectGeneralizable(a.from(), level, acc);
        acc = collectGeneralizable(a.to(), level, acc);
      }
      case Ty.Con c -> {
        java.util.List<Ty> args = c.args();
        for (int i = 0, n = args.size(); i < n; i++) {
          acc = collectGeneralizable(args.get(i), level, acc);
        }
      }
      case Ty.Tuple tup -> {
        java.util.List<Ty> items = tup.items();
        for (int i = 0, n = items.size(); i < n; i++) {
          acc = collectGeneralizable(items.get(i), level, acc);
        }
      }
      case Ty.Record r -> {
        for (Ty f : r.fields().values()) {
          acc = collectGeneralizable(f, level, acc);
        }
        if (r.tail() != null) {
          acc = collectGeneralizable(r.tail(), level, acc);
        }
      }
      case Ty.Unit ignored -> {}
    }
    return acc;
  }

  /** Instantiates a scheme with fresh variables at {@code level}. */
  public static Ty instantiate(Scheme scheme, int level) {
    java.util.List<Ty.Var> vars = scheme.vars();
    if (vars.isEmpty()) {
      return scheme.body();
    }
    Map<Ty.Var, Ty.Var> fresh = new IdentityHashMap<>(vars.size() * 2);
    for (int i = 0, n = vars.size(); i < n; i++) {
      Ty.Var v = vars.get(i);
      fresh.put(v, new Ty.Var(level, v.constraint));
    }
    return copy(scheme.body(), fresh);
  }

  private static Ty copy(Ty type, Map<Ty.Var, Ty.Var> fresh) {
    Ty t = prune(type);
    return switch (t) {
      case Ty.Var v -> fresh.getOrDefault(v, v);
      case Ty.Arrow a -> {
        Ty f = copy(a.from(), fresh);
        Ty to = copy(a.to(), fresh);
        yield (f == a.from() && to == a.to()) ? a : new Ty.Arrow(f, to);
      }
      case Ty.Con c -> {
        java.util.List<Ty> args = c.args();
        if (args.isEmpty()) {
          yield c;
        }
        int n = args.size();
        java.util.List<Ty> next = null;
        for (int i = 0; i < n; i++) {
          Ty old = args.get(i);
          Ty cp = copy(old, fresh);
          if (next != null) {
            next.add(cp);
          } else if (cp != old) {
            next = new ArrayList<>(n);
            for (int j = 0; j < i; j++) next.add(args.get(j));
            next.add(cp);
          }
        }
        yield next == null ? c : new Ty.Con(c.name(), next);
      }
      case Ty.Tuple tup -> {
        java.util.List<Ty> items = tup.items();
        int n = items.size();
        java.util.List<Ty> next = null;
        for (int i = 0; i < n; i++) {
          Ty old = items.get(i);
          Ty cp = copy(old, fresh);
          if (next != null) {
            next.add(cp);
          } else if (cp != old) {
            next = new ArrayList<>(n);
            for (int j = 0; j < i; j++) next.add(items.get(j));
            next.add(cp);
          }
        }
        yield next == null ? tup : new Ty.Tuple(next);
      }
      case Ty.Record r -> {
        boolean changed = false;
        Ty oldTail = r.tail();
        Ty newTail = oldTail == null ? null : copy(oldTail, fresh);
        if (newTail != oldTail) {
          changed = true;
        }
        Map<String, Ty> fields = new LinkedHashMap<>(r.fields().size() * 2);
        for (Map.Entry<String, Ty> e : r.fields().entrySet()) {
          Ty oldV = e.getValue();
          Ty newV = copy(oldV, fresh);
          if (newV != oldV) changed = true;
          fields.put(e.getKey(), newV);
        }
        yield changed ? new Ty.Record(fields, newTail) : r;
      }
      case Ty.Unit u -> u;
    };
  }

  // --- pretty-printing ---------------------------------------------------

  public static String show(Ty type) {
    return show(type, new IdentityHashMap<>(), new int[] {0});
  }

  private static String show(Ty type, Map<Ty.Var, String> names, int[] next) {
    Ty t = prune(type);
    return switch (t) {
      case Ty.Var v -> {
        String name = names.computeIfAbsent(v, k -> varName(next[0]++));
        yield switch (v.constraint) {
          case NUMBER -> "number" + name.substring(1);
          case COMPARABLE -> "comparable" + name.substring(1);
          case APPENDABLE -> "appendable" + name.substring(1);
          case COMPAPPEND -> "compappend" + name.substring(1);
          case NONE -> name;
        };
      }
      case Ty.Arrow a -> {
        String from = show(a.from(), names, next);
        if (prune(a.from()) instanceof Ty.Arrow) {
          from = "(" + from + ")";
        }
        yield from + " -> " + show(a.to(), names, next);
      }
      case Ty.Con c -> {
        if (c.args().isEmpty()) {
          yield c.name();
        }
        yield c.name() + " "
            + c.args().stream().map(x -> showArg(x, names, next)).collect(Collectors.joining(" "));
      }
      case Ty.Tuple tup ->
          tup.items().stream()
              .map(x -> show(x, names, next))
              .collect(Collectors.joining(", ", "(", ")"));
      case Ty.Record r -> {
        String body =
            r.fields().entrySet().stream()
                .map(e -> e.getKey() + " : " + show(e.getValue(), names, next))
                .collect(Collectors.joining(", "));
        yield "{ " + body + " }";
      }
      case Ty.Unit ignored -> "()";
    };
  }

  private static String showArg(Ty type, Map<Ty.Var, String> names, int[] next) {
    Ty t = prune(type);
    String s = show(t, names, next);
    if ((t instanceof Ty.Con c && !c.args().isEmpty()) || t instanceof Ty.Arrow) {
      return "(" + s + ")";
    }
    return s;
  }

  private static String varName(int i) {
    return "" + (char) ('a' + (i % 26)) + (i < 26 ? "" : Integer.toString(i / 26));
  }
}
