package pl.matsuo.elm.codegen.ts;

import java.util.List;
import java.util.stream.Collectors;

/**
 * TypeScript type expressions.
 *
 * <p>The TS backend builds a real type AST rather than concatenating strings, for two reasons that
 * the {@code js} backend never had: {@code --lang js} must be able to <em>erase</em> every
 * annotation (a printer flag, not a second code path), and the same declaration is printed into
 * three different framework shapes. Keeping types structured means erasure and reshaping are both
 * tree walks.
 */
public sealed interface TsType {

  /** A built-in name printed verbatim: {@code number}, {@code string}, {@code unknown}, … */
  record Prim(String name) implements TsType {}

  /** A named type, possibly applied: {@code Maybe<number>}, {@code List<A>}, {@code Model}. */
  record Ref(String name, List<TsType> args) implements TsType {
    public Ref(String name) {
      this(name, List.of());
    }
  }

  /** A generic parameter standing for an Elm type variable, e.g. {@code A}. */
  record Var(String name) implements TsType {}

  /**
   * A function type. Elm's curried {@code a -> b -> c} is nested — {@code Fn([A], Fn([B], C))} —
   * which prints as {@code (_0: A) => (_0: B) => C}.
   *
   * <p>{@code typeParams} lets a <em>curried</em> function bind each type variable at the level
   * that first mentions it, printing {@code <$b>(…) => …}. TypeScript fixes every type parameter
   * at the first application, so a signature that bound them all up front would infer
   * {@code unknown} for any variable only a later argument determines — which is most of them in
   * an idiomatic Elm pipeline.
   */
  record Fn(List<String> typeParams, List<TsType> params, TsType ret) implements TsType {
    public Fn(List<TsType> params, TsType ret) {
      this(List.of(), params, ret);
    }
  }

  /** An object type {@code { x: number; y: string }}. */
  record Obj(List<Field> fields) implements TsType {
    public record Field(String name, TsType type) {}
  }

  /** A tuple type {@code [A, B]} — used for a custom type's payload array. */
  record Tuple(List<TsType> items) implements TsType {}

  /** A union {@code A | B | C}. */
  record Union(List<TsType> members) implements TsType {}

  /**
   * An intersection {@code A & B}. Elm's extensible record {@code { base | x : Int }} maps here:
   * the row variable and the known fields are both required of the value.
   */
  record Inter(List<TsType> members) implements TsType {}

  /** A string-literal type, e.g. the {@code "Just"} in a discriminated union's tag field. */
  record StrLit(String value) implements TsType {}

  TsType NUMBER = new Prim("number");
  TsType STRING = new Prim("string");
  TsType BOOLEAN = new Prim("boolean");
  TsType UNKNOWN = new Prim("unknown");
  TsType VOID = new Prim("void");
  TsType NEVER = new Prim("never");
  TsType ANY = new Prim("any");

  static TsType ref(String name, TsType... args) {
    return new Ref(name, List.of(args));
  }

  /** {@code (a: from) => to}. */
  static TsType fn1(TsType from, TsType to) {
    return new Fn(List.of(from), to);
  }

  /** Curries a parameter list into nested single-argument arrows, Elm-style. */
  static TsType curried(List<TsType> params, TsType ret) {
    TsType out = ret;
    for (int i = params.size() - 1; i >= 0; i--) {
      out = new Fn(List.of(params.get(i)), out);
    }
    return out;
  }

  /** Every {@link Var} name occurring in this type, in first-seen order — the generic parameters. */
  static List<String> freeVars(TsType t) {
    java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
    collectVars(t, out);
    return List.copyOf(out);
  }

  private static void collectVars(TsType t, java.util.Set<String> out) {
    switch (t) {
      case Var v -> out.add(v.name());
      case Ref r -> r.args().forEach(a -> collectVars(a, out));
      case Fn f -> {
        f.params().forEach(p -> collectVars(p, out));
        collectVars(f.ret(), out);
        // A variable bound by an inner level is not free in the whole signature.
        out.removeAll(f.typeParams());
      }
      case Obj o -> o.fields().forEach(f -> collectVars(f.type(), out));
      case Tuple tu -> tu.items().forEach(i -> collectVars(i, out));
      case Union u -> u.members().forEach(m -> collectVars(m, out));
      case Inter in -> in.members().forEach(m -> collectVars(m, out));
      case Prim ignored -> {}
      case StrLit ignored -> {}
    }
  }

  /** Renders the type as TypeScript source (the printer delegates here). */
  static String show(TsType t) {
    return switch (t) {
      case Prim p -> p.name();
      case Var v -> v.name();
      case StrLit s -> "\"" + s.value().replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
      case Ref r ->
          r.args().isEmpty()
              ? r.name()
              : r.name() + "<" + r.args().stream().map(TsType::show).collect(Collectors.joining(", ")) + ">";
      case Tuple tu -> "[" + tu.items().stream().map(TsType::show).collect(Collectors.joining(", ")) + "]";
      case Obj o ->
          o.fields().isEmpty()
              ? "{}"
              : "{ "
                  + o.fields().stream()
                      .map(f -> propKey(f.name()) + ": " + show(f.type()))
                      .collect(Collectors.joining("; "))
                  + " }";
      case Union u -> u.members().stream().map(TsType::showInUnion).collect(Collectors.joining(" | "));
      case Inter in -> in.members().stream().map(TsType::showInUnion).collect(Collectors.joining(" & "));
      case Fn f -> {
        String params = "";
        for (int i = 0; i < f.params().size(); i++) {
          params += (i > 0 ? ", " : "") + "_" + i + ": " + show(f.params().get(i));
        }
        String generics = f.typeParams().isEmpty() ? "" : "<" + String.join(", ", f.typeParams()) + ">";
        yield generics + "(" + params + ") => " + show(f.ret());
      }
    };
  }

  /** A union/intersection member needs parentheses when it is itself a function, union or mix. */
  private static String showInUnion(TsType t) {
    return (t instanceof Fn || t instanceof Union || t instanceof Inter) ? "(" + show(t) + ")" : show(t);
  }

  /** An object key: bare when it is a plain identifier, quoted otherwise. */
  static String propKey(String name) {
    boolean plain = !name.isEmpty() && (Character.isLetter(name.charAt(0)) || name.charAt(0) == '_' || name.charAt(0) == '$');
    for (int i = 1; plain && i < name.length(); i++) {
      char c = name.charAt(i);
      plain = Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
    return plain ? name : "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }
}
