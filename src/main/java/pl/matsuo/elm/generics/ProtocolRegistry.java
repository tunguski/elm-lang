package pl.matsuo.elm.generics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import pl.matsuo.elm.ast.Decl;
import pl.matsuo.elm.ast.Expr;
import pl.matsuo.elm.ast.Type;
import pl.matsuo.elm.error.Position;
import pl.matsuo.elm.types.Ty;
import pl.matsuo.elm.types.Types;

/**
 * Compile-time registry of {@code protocol} and {@code instance} declarations, scoped per module
 * and propagated across imports (mirroring how {@link pl.matsuo.elm.types.Infer} scopes aliases and
 * unions).
 *
 * <p>Also manages type matching for polymorphic instances (e.g. {@code instance Json.Codec (List
 * a)}), associated-type lookup (e.g. {@code Tea.Msg m}), and deterministic naming of synthesized
 * instance values and {@code Tea.MsgOf} union types.
 */
public final class ProtocolRegistry {

  /** A registered {@code protocol Name a where ...} declaration. */
  public record ProtocolDef(
      String definingModule,
      String name,
      List<String> params,
      List<String> assocTypes,
      Map<String, Type> methods,
      Map<String, Expr> hooks,
      Position pos) {

    public String canonicalName() {
      return definingModule + "." + name;
    }

    /** Whether record derivation skips non-matching fields ({@code fields = matching}). */
    public boolean isSparseFields() {
      return hookWord("fields").equals("matching");
    }

    /** Optional special derivation kind ({@code fieldTable}, {@code teaRouter}, {@code teaExplicitRouter}). */
    public String kind() {
      return hookWord("kind");
    }

    public String hookWord(String key) {
      Expr e = hooks.get(key);
      if (e instanceof Expr.Var v && v.module() == null) {
        return v.name();
      }
      return "";
    }

    public boolean hasHook(String key) {
      return hooks.containsKey(key);
    }

    public boolean isBuilderRecord() {
      return hasHook("initField") && hasHook("compileStart") && hasHook("compileField")
          && hasHook("compileFinish") && hasHook("wrapRecord");
    }

    public boolean isDirectRecord() {
      return hasHook("recordStart") && hasHook("recordField") && hasHook("recordFinish");
    }

    public boolean supportsUnion() {
      return hasHook("unionStart") && hasHook("unionFinish");
    }

    public boolean supportsLazy() {
      return hasHook("lazy");
    }
  }

  /** A registered {@code instance Protocol TargetType ...} declaration. */
  public record InstanceDef(
      String definingModule,
      String canonicalProtocol,
      Type targetType,
      String syntheticValueName,
      Optional<Expr> value,
      Map<String, Type> assocTypes,
      Map<String, Expr> members,
      Position pos) {}

  /** Result of matching a target {@link Ty} against a registered {@link InstanceDef}. */
  public record InstanceMatch(InstanceDef instance, Map<String, Ty> typeVarBindings) {}

  /** A synthesized {@code Tea.MsgOf} union type plus its field/variant mapping. */
  public record SynthesizedMsgUnion(
      String unionName,
      Decl.Union decl,
      List<SlotMapping> slots,
      boolean isUnionModel) {

    public record SlotMapping(
        String keyName, String ctorName, Ty childModelTy, Ty childMsgTy, InstanceMatch component) {}
  }

  /** Computes the deterministic top-level value name for an {@code instance} declaration. */
  public static String syntheticInstanceName(String canonicalProtocol, Type targetType) {
    return "gen_inst_" + sanitize(canonicalProtocol) + "_" + sanitize(typeKey(targetType));
  }

  /** Computes a deterministic Elm constructor-safe name for a synthesized {@code Tea.MsgOf} union. */
  public static String sanitize(String s) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (Character.isLetterOrDigit(c)) {
        sb.append(c);
      } else {
        sb.append('_');
      }
    }
    return sb.toString();
  }

  /** Canonical string key of a surface {@link Type} for synthetic naming. */
  public static String typeKey(Type t) {
    return switch (t) {
      case Type.Var v -> v.name();
      case Type.Unit ignored -> "Unit";
      case Type.Con c -> {
        String base = c.module() == null ? c.name() : c.module() + "_" + c.name();
        if (c.args().isEmpty()) {
          yield base;
        }
        StringBuilder sb = new StringBuilder(base);
        for (Type a : c.args()) {
          sb.append("_").append(typeKey(a));
        }
        yield sb.toString();
      }
      case Type.Tuple tu -> "Tuple" + tu.items().size();
      case Type.Arrow a -> "Fn_" + typeKey(a.from()) + "_" + typeKey(a.to());
      case Type.Record r -> {
        StringBuilder sb = new StringBuilder("Rec");
        for (Type.Record.Field f : r.fields()) {
          sb.append("_").append(f.name());
        }
        yield sb.toString();
      }
    };
  }

  /** Canonical string key of an inference {@link Ty} (used for recursion guards & synthetic names). */
  public static String tyKey(Ty t0) {
    StringBuilder sb = new StringBuilder();
    appendTyKey(Types.deepPrune(t0), sb);
    return sb.toString();
  }

  private static void appendTyKey(Ty t0, StringBuilder sb) {
    Ty t = Types.prune(t0);
    switch (t) {
      case Ty.Var v -> sb.append('v').append(v.id);
      case Ty.Unit ignored -> sb.append("Unit");
      case Ty.Con c -> {
        sb.append(c.name());
        List<Ty> args = c.args();
        for (int i = 0, n = args.size(); i < n; i++) {
          sb.append('_');
          appendTyKey(args.get(i), sb);
        }
      }
      case Ty.Tuple tu -> {
        List<Ty> items = tu.items();
        sb.append("Tuple").append(items.size());
        for (int i = 0, n = items.size(); i < n; i++) {
          sb.append('_');
          appendTyKey(items.get(i), sb);
        }
      }
      case Ty.Arrow a -> {
        sb.append("Fn_");
        appendTyKey(a.from(), sb);
        sb.append('_');
        appendTyKey(a.to(), sb);
      }
      case Ty.Record r -> {
        sb.append("Rec");
        for (var e : r.fields().entrySet()) {
          sb.append('_').append(e.getKey()).append('_');
          appendTyKey(e.getValue(), sb);
        }
      }
    }
  }

  /**
   * Matches a concrete/inferred {@code target} type against an instance's {@code pattern} surface
   * type. Lowercase {@link Type.Var}s in {@code pattern} bind to the corresponding sub-types of
   * {@code target}. Returns {@code Optional.empty()} on mismatch.
   */
  public static Optional<Map<String, Ty>> matchTarget(Type pattern, Ty target0) {
    Ty target = Types.prune(target0);
    // Fast-path rejection before allocating a bindings map (eliminates ~95% of map allocations).
    if (pattern instanceof Type.Con pc) {
      if (!(target instanceof Ty.Con tc)
          || pc.args().size() != tc.args().size()
          || !pc.name().equals(tc.name())) {
        return Optional.empty();
      }
      if (pc.args().isEmpty()) {
        return Optional.of(Map.of());
      }
    } else if (pattern instanceof Type.Unit) {
      return target instanceof Ty.Unit ? Optional.of(Map.of()) : Optional.empty();
    } else if (pattern instanceof Type.Tuple pt) {
      if (!(target instanceof Ty.Tuple tt) || pt.items().size() != tt.items().size()) {
        return Optional.empty();
      }
    } else if (pattern instanceof Type.Arrow && !(target instanceof Ty.Arrow)) {
      return Optional.empty();
    } else if (pattern instanceof Type.Record && !(target instanceof Ty.Record)) {
      return Optional.empty();
    }
    Map<String, Ty> bindings = new LinkedHashMap<>();
    if (matchInto(pattern, target, bindings)) {
      return Optional.of(bindings);
    }
    return Optional.empty();
  }

  private static boolean matchInto(Type pat, Ty target0, Map<String, Ty> bindings) {
    Ty target = Types.prune(target0);
    return switch (pat) {
      case Type.Var v -> {
        Ty existing = bindings.get(v.name());
        if (existing != null) {
          yield tyEquals(existing, target);
        }
        bindings.put(v.name(), target);
        yield true;
      }
      case Type.Unit ignored -> target instanceof Ty.Unit;
      case Type.Tuple pt -> {
        if (!(target instanceof Ty.Tuple tt) || pt.items().size() != tt.items().size()) {
          yield false;
        }
        for (int i = 0; i < pt.items().size(); i++) {
          if (!matchInto(pt.items().get(i), tt.items().get(i), bindings)) {
            yield false;
          }
        }
        yield true;
      }
      case Type.Arrow pa -> {
        if (!(target instanceof Ty.Arrow ta)) {
          yield false;
        }
        yield matchInto(pa.from(), ta.from(), bindings) && matchInto(pa.to(), ta.to(), bindings);
      }
      case Type.Con pc -> {
        if (!(target instanceof Ty.Con tc)) {
          yield false;
        }
        // Match either simple name or qualified name.
        if (!pc.name().equals(tc.name()) || pc.args().size() != tc.args().size()) {
          yield false;
        }
        for (int i = 0; i < pc.args().size(); i++) {
          if (!matchInto(pc.args().get(i), tc.args().get(i), bindings)) {
            yield false;
          }
        }
        yield true;
      }
      case Type.Record pr -> {
        if (!(target instanceof Ty.Record tr) || tr.tail() != null) {
          yield false;
        }
        if (pr.fields().size() != tr.fields().size()) {
          yield false;
        }
        for (Type.Record.Field f : pr.fields()) {
          Ty tv = tr.fields().get(f.name());
          if (tv == null || !matchInto(f.type(), tv, bindings)) {
            yield false;
          }
        }
        yield true;
      }
    };
  }

  /** Structural equality on pruned inference types (used for matching overrides and repeated vars). */
  public static boolean tyEquals(Ty a0, Ty b0) {
    Ty a = Types.prune(a0);
    Ty b = Types.prune(b0);
    if (a == b) {
      return true;
    }
    if (a instanceof Ty.Var va && b instanceof Ty.Var vb) {
      return va.id == vb.id;
    }
    if (a instanceof Ty.Unit && b instanceof Ty.Unit) {
      return true;
    }
    if (a instanceof Ty.Con ca && b instanceof Ty.Con cb) {
      if (!ca.name().equals(cb.name()) || ca.args().size() != cb.args().size()) {
        return false;
      }
      for (int i = 0; i < ca.args().size(); i++) {
        if (!tyEquals(ca.args().get(i), cb.args().get(i))) {
          return false;
        }
      }
      return true;
    }
    if (a instanceof Ty.Tuple ta && b instanceof Ty.Tuple tb) {
      if (ta.items().size() != tb.items().size()) {
        return false;
      }
      for (int i = 0; i < ta.items().size(); i++) {
        if (!tyEquals(ta.items().get(i), tb.items().get(i))) {
          return false;
        }
      }
      return true;
    }
    if (a instanceof Ty.Arrow aa && b instanceof Ty.Arrow bb) {
      return tyEquals(aa.from(), bb.from()) && tyEquals(aa.to(), bb.to());
    }
    if (a instanceof Ty.Record ra && b instanceof Ty.Record rb) {
      if ((ra.tail() == null) != (rb.tail() == null)) {
        return false;
      }
      if (ra.fields().size() != rb.fields().size()) {
        return false;
      }
      for (var e : ra.fields().entrySet()) {
        Ty other = rb.fields().get(e.getKey());
        if (other == null || !tyEquals(e.getValue(), other)) {
          return false;
        }
      }
      return ra.tail() == null || tyEquals(ra.tail(), rb.tail());
    }
    return false;
  }

  /**
   * Collects the ordered type parameter names appearing in a pattern {@link Type} (in left-to-right
   * order of first occurrence), matching the argument order of parameterized instance functions such
   * as {@code list : Codec a -> Codec (List a)} or {@code result : Codec e -> Codec a -> Codec
   * (Result e a)}.
   */
  public static List<String> patternTypeVars(Type t) {
    List<String> out = new ArrayList<>();
    collectTypeVars(t, out);
    return out;
  }

  private static void collectTypeVars(Type t, List<String> out) {
    switch (t) {
      case Type.Var v -> {
        if (!out.contains(v.name())) {
          out.add(v.name());
        }
      }
      case Type.Unit ignored -> {}
      case Type.Arrow a -> {
        collectTypeVars(a.from(), out);
        collectTypeVars(a.to(), out);
      }
      case Type.Tuple tu -> tu.items().forEach(i -> collectTypeVars(i, out));
      case Type.Con c -> c.args().forEach(i -> collectTypeVars(i, out));
      case Type.Record r -> r.fields().forEach(f -> collectTypeVars(f.type(), out));
    }
  }

  /**
   * Converts an inference {@link Ty} back into a surface {@link Type} (for synthesized union
   * declarations and expanded type annotations).
   */
  public static Type tyToAst(Ty t0) {
    return tyToAstPruned(Types.deepPrune(t0));
  }

  private static Type tyToAstPruned(Ty t0) {
    Ty t = Types.prune(t0);
    return switch (t) {
      case Ty.Var v -> new Type.Var("t" + v.id);
      case Ty.Unit ignored -> new Type.Unit();
      case Ty.Arrow a -> new Type.Arrow(tyToAstPruned(a.from()), tyToAstPruned(a.to()));
      case Ty.Tuple tu -> {
        List<Ty> items = tu.items();
        List<Type> out = new ArrayList<>(items.size());
        for (int i = 0, n = items.size(); i < n; i++) out.add(tyToAstPruned(items.get(i)));
        yield new Type.Tuple(out);
      }
      case Ty.Con c -> {
        int dot = c.name().lastIndexOf('.');
        String mod = dot > 0 ? c.name().substring(0, dot) : null;
        String name = dot > 0 ? c.name().substring(dot + 1) : c.name();
        List<Ty> args = c.args();
        if (args.isEmpty()) {
          yield new Type.Con(mod, name, List.of());
        }
        List<Type> out = new ArrayList<>(args.size());
        for (int i = 0, n = args.size(); i < n; i++) out.add(tyToAstPruned(args.get(i)));
        yield new Type.Con(mod, name, out);
      }
      case Ty.Record r -> {
        List<Type.Record.Field> fields = new ArrayList<>(r.fields().size());
        for (var e : r.fields().entrySet()) {
          fields.add(new Type.Record.Field(e.getKey(), tyToAstPruned(e.getValue())));
        }
        Optional<String> base =
            r.tail() instanceof Ty.Var v ? Optional.of("r" + v.id) : Optional.empty();
        yield new Type.Record(base, fields);
      }
    };
  }

  /**
   * Finds the most specific matching instance for {@code canonicalProtocol} and {@code target}
   * (concrete match beats parameterized match; earlier/local registration wins ties).
   */
  public static Optional<InstanceMatch> findInstance(
      List<InstanceDef> candidates, Ty target) {
    if (candidates == null || candidates.isEmpty()) {
      return Optional.empty();
    }
    InstanceMatch best = null;
    int bestVars = Integer.MAX_VALUE;
    for (InstanceDef inst : candidates) {
      Optional<Map<String, Ty>> m = matchTarget(inst.targetType(), target);
      if (m.isPresent()) {
        int varCount = m.get().size();
        if (best == null || varCount < bestVars) {
          best = new InstanceMatch(inst, m.get());
          bestVars = varCount;
          if (varCount == 0) {
            break; // exact concrete match
          }
        }
      }
    }
    return Optional.ofNullable(best);
  }

  /**
   * Finds the most specific matching {@code Tea.Component} instance for {@code target}, verifying
   * recursively that any child type variable referenced via {@code Tea.Msg <var>} inside the
   * instance's associated {@code type Msg = ...} also has a matching {@code Tea.Component}
   * instance. Prevents parameterized containers (e.g. {@code Maybe child}, {@code Dict comparable
   * child}) from matching non-component fields like {@code Maybe String} or {@code Dict String Int}.
   */
  public static Optional<InstanceMatch> findComponentInstance(
      List<InstanceDef> candidates, Ty target) {
    if (candidates == null || candidates.isEmpty()) {
      return Optional.empty();
    }
    InstanceMatch best = null;
    int bestVars = Integer.MAX_VALUE;
    for (InstanceDef inst : candidates) {
      Optional<Map<String, Ty>> m = matchTarget(inst.targetType(), target);
      if (m.isEmpty()) {
        continue;
      }
      Type assocMsg = inst.assocTypes().get("Msg");
      if (assocMsg != null) {
        List<String> reqVars = new ArrayList<>();
        collectTeaMsgVars(assocMsg, reqVars);
        boolean ok = true;
        for (String tv : reqVars) {
          Ty childTy = m.get().get(tv);
          if (childTy == null || findComponentInstance(candidates, childTy).isEmpty()) {
            ok = false;
            break;
          }
        }
        if (!ok) {
          continue;
        }
      }
      int varCount = m.get().size();
      if (best == null || varCount < bestVars) {
        best = new InstanceMatch(inst, m.get());
        bestVars = varCount;
        if (varCount == 0) {
          break;
        }
      }
    }
    return Optional.ofNullable(best);
  }

  private static void collectTeaMsgVars(Type t, List<String> out) {
    switch (t) {
      case Type.Con c -> {
        if ((c.module() == null || c.module().equals("Tea"))
            && c.name().equals("Msg")
            && c.args().size() == 1
            && c.args().get(0) instanceof Type.Var v) {
          out.add(v.name());
        } else {
          for (Type arg : c.args()) {
            collectTeaMsgVars(arg, out);
          }
        }
      }
      case Type.Tuple tup -> {
        for (Type item : tup.items()) {
          collectTeaMsgVars(item, out);
        }
      }
      case Type.Arrow arr -> {
        collectTeaMsgVars(arr.from(), out);
        collectTeaMsgVars(arr.to(), out);
      }
      case Type.Record rec -> {
        for (Type.Record.Field f : rec.fields()) {
          collectTeaMsgVars(f.type(), out);
        }
      }
      case Type.Var ignored -> {}
      case Type.Unit ignored -> {}
    }
  }

  /**
   * Qualifies an expression from a protocol's defining module so that when it is spliced into
   * another module during elaboration, unqualified local references resolve to the protocol module.
   */
  public static Expr qualifyFrom(String definingModule, String currentModule, Expr e) {
    if (definingModule == null || definingModule.equals(currentModule)) {
      return e;
    }
    return switch (e) {
      case Expr.Var v ->
          v.module() == null ? new Expr.Var(definingModule, v.name(), v.pos()) : v;
      case Expr.Ctor c ->
          c.module() == null ? new Expr.Ctor(definingModule, c.name(), c.pos()) : c;
      case Expr.App a ->
          new Expr.App(
              qualifyFrom(definingModule, currentModule, a.fn()),
              qualifyFrom(definingModule, currentModule, a.arg()),
              a.pos());
      default -> e;
    };
  }

  /** Helper to create a fresh map for module-scoped tables. */
  public static Map<String, List<InstanceDef>> copyInstanceMap(
      Map<String, List<InstanceDef>> src) {
    Map<String, List<InstanceDef>> out = new HashMap<>();
    src.forEach((k, v) -> out.put(k, new ArrayList<>(v)));
    return out;
  }
}
